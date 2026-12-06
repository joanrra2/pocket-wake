using System.Diagnostics;
using System.Runtime.Versioning;
using System.Security.Cryptography;
using System.Text;

namespace PocketWake.Agent.Core;

/// <summary>
/// Where the agent's broker password lives, so that it isn't kept in plain text:
/// <list type="bullet">
/// <item>Windows: <c>broker.passwordProtected</c>, encrypted with DPAPI for the account the
/// service runs as (LocalSystem). The service encrypts a plain <c>broker.password</c> itself
/// on start and rewrites the file; only that account on that PC can decrypt it.</item>
/// <item>Linux: a systemd credential (<c>broker-password.cred</c> next to the config,
/// encrypted with <c>systemd-creds</c>, tied to the TPM or the host key). systemd decrypts it
/// into <c>$CREDENTIALS_DIRECTORY</c> for the service only.</item>
/// <item>macOS (experimental): the System keychain, an item only root can read.</item>
/// </list>
/// A plain <c>broker.password</c> still works everywhere (development, older systemd).
/// </summary>
public static class BrokerSecret
{
    public const string CredentialName = "broker-password";
    public const string CredentialFile = "broker-password.cred";
    public const string DpapiPrefix = "dpapi:";
    public const string KeychainService = "PocketWake.Agent";
    public const string KeychainAccount = CredentialName;
    public const string SystemKeychain = "/Library/Keychains/System.keychain";
    private static readonly byte[] Entropy = "PocketWake.Agent/broker.password"u8.ToArray();

    /// <summary>The credential systemd decrypted for this service, or null.</summary>
    public static string? FromCredentials(string? credentialsDirectory)
    {
        if (string.IsNullOrEmpty(credentialsDirectory)) return null;
        var file = Path.Combine(credentialsDirectory, CredentialName);
        return File.Exists(file) ? File.ReadAllText(file).TrimEnd('\r', '\n') : null;
    }

    /// <summary>True when the config may leave <c>broker.password</c> empty.</summary>
    public static bool HasCredential(string configPath, string? credentialsDirectory) =>
        FromCredentials(credentialsDirectory) is { Length: > 0 } ||
        File.Exists(Path.Combine(Path.GetDirectoryName(Path.GetFullPath(configPath)) ?? ".", CredentialFile)) ||
        (OperatingSystem.IsMacOS() && Environment.IsPrivilegedProcess && FromKeychain() is { Length: > 0 });

    /// <summary>The password to log in with. Throws with a message to show when it can't be read.</summary>
    public static string Resolve(BrokerConfig b, string? credentialsDirectory)
    {
        if (FromCredentials(credentialsDirectory) is { Length: > 0 } cred) return cred;
        if (!string.IsNullOrEmpty(b.PasswordProtected))
        {
            if (!OperatingSystem.IsWindows()) throw new InvalidOperationException("broker.passwordProtected only works on Windows");
            return Unprotect(b.PasswordProtected);
        }
        if (string.IsNullOrEmpty(b.Password) && OperatingSystem.IsMacOS())
            return FromKeychain() is { Length: > 0 } k ? k
                : throw new InvalidOperationException("broker.password is empty and the System keychain has no Pocket Wake password (the agent must run as root)");
        return b.Password;
    }

    /// <summary>macOS: the password in the System keychain, or null (none there, or not root).</summary>
    [SupportedOSPlatform("macos")]
    public static string? FromKeychain()
    {
        var (code, output) = Platform.MacPlatform.Run("security", "find-generic-password",
            "-s", KeychainService, "-a", KeychainAccount, "-w", SystemKeychain);
        return code == 0 ? output.TrimEnd('\r', '\n') : null;
    }

    /// <summary>
    /// macOS: stores the plain password in the System keychain and removes it from the config.
    /// Returns a message; throws when it couldn't be stored (the config is then left alone).
    /// </summary>
    [SupportedOSPlatform("macos")]
    public static string ProtectWithKeychain(string configPath, AgentConfig cfg)
    {
        if (string.IsNullOrEmpty(cfg.Broker.Password)) return "No plain password in the config: nothing to encrypt";
        // Through security's interactive mode on stdin, so the password never shows in a process list.
        var psi = new ProcessStartInfo("security")
        {
            RedirectStandardInput = true,
            RedirectStandardError = true,
            RedirectStandardOutput = true,
            UseShellExecute = false,
        };
        psi.ArgumentList.Add("-i");
        string err;
        using (var p = Process.Start(psi) ?? throw new InvalidOperationException("Can't run security"))
        {
            p.StandardInput.Write($"add-generic-password -U -s {SecurityQuote(KeychainService)} -a {SecurityQuote(KeychainAccount)} " +
                $"-l {SecurityQuote("Pocket Wake agent broker password")} -w {SecurityQuote(cfg.Broker.Password)} {SecurityQuote(SystemKeychain)}\n");
            p.StandardInput.Close();
            var stderr = p.StandardError.ReadToEndAsync();
            p.StandardOutput.ReadToEnd();
            err = stderr.Result;
            p.WaitForExit();
        }
        // security -i doesn't always fail with an exit code: read it back instead.
        if (FromKeychain() != cfg.Broker.Password)
            throw new InvalidOperationException($"couldn't store it in the System keychain (run as root): {err.Trim()}");
        Save(configPath, cfg with { Broker = cfg.Broker with { Password = "" } });
        return $"Stored the broker password in the System keychain and removed it from {configPath}";
    }

    /// <summary>A double-quoted argument for <c>security -i</c>.</summary>
    internal static string SecurityQuote(string s) => "\"" + s.Replace("\\", "\\\\").Replace("\"", "\\\"") + "\"";

    [SupportedOSPlatform("windows")]
    public static string Protect(string plain) =>
        DpapiPrefix + Convert.ToBase64String(ProtectedData.Protect(Encoding.UTF8.GetBytes(plain), Entropy, DataProtectionScope.CurrentUser));

    [SupportedOSPlatform("windows")]
    public static string Unprotect(string value)
    {
        if (!value.StartsWith(DpapiPrefix, StringComparison.Ordinal))
            throw new InvalidOperationException("broker.passwordProtected isn't a value this agent wrote");
        try
        {
            return Encoding.UTF8.GetString(ProtectedData.Unprotect(Convert.FromBase64String(value[DpapiPrefix.Length..]), Entropy, DataProtectionScope.CurrentUser));
        }
        catch (Exception e) when (e is CryptographicException or FormatException)
        {
            throw new InvalidOperationException(
                "Can't decrypt broker.passwordProtected: it was encrypted by another account or PC. " +
                "Put the password in broker.password (plain text), remove broker.passwordProtected and restart the service: it encrypts it again.");
        }
    }

    /// <summary>
    /// The config with its plain password encrypted, or null when there's nothing to do.
    /// Run by the Windows service on start, as the account that will decrypt it.
    /// </summary>
    [SupportedOSPlatform("windows")]
    public static AgentConfig? Protected(AgentConfig cfg) =>
        string.IsNullOrEmpty(cfg.Broker.Password)
            ? null
            : cfg with { Broker = cfg.Broker with { Password = "", PasswordProtected = Protect(cfg.Broker.Password) } };

    /// <summary>
    /// Linux: encrypts the plain password into a systemd credential next to the config and
    /// removes it from the config. Returns a message; throws when systemd-creds can't do it.
    /// </summary>
    [SupportedOSPlatform("linux")]
    public static string ProtectWithSystemd(string configPath, AgentConfig cfg)
    {
        if (string.IsNullOrEmpty(cfg.Broker.Password)) return "No plain password in the config: nothing to encrypt";
        var cred = Path.Combine(Path.GetDirectoryName(Path.GetFullPath(configPath)) ?? ".", CredentialFile);
        var psi = new ProcessStartInfo("systemd-creds")
        {
            RedirectStandardInput = true,
            RedirectStandardError = true,
            RedirectStandardOutput = true,
            UseShellExecute = false,
        };
        foreach (var a in new[] { "encrypt", $"--name={CredentialName}", "-", cred }) psi.ArgumentList.Add(a);
        using (var p = Process.Start(psi) ?? throw new InvalidOperationException("Can't run systemd-creds"))
        {
            p.StandardInput.Write(cfg.Broker.Password);
            p.StandardInput.Close();
            var err = p.StandardError.ReadToEnd();
            p.WaitForExit();
            if (p.ExitCode != 0) throw new InvalidOperationException($"systemd-creds encrypt failed: {err.Trim()}");
        }
        File.SetUnixFileMode(cred, UnixFileMode.UserRead | UnixFileMode.UserWrite);
        Save(configPath, cfg with { Broker = cfg.Broker with { Password = "" } });
        return $"Encrypted the broker password into {cred} and removed it from {configPath}";
    }

    /// <summary>Replaces the config file in one step, so a crash never leaves half a file.</summary>
    public static void Save(string configPath, AgentConfig cfg)
    {
        var tmp = configPath + ".tmp";
        File.WriteAllText(tmp, cfg.ToJson(), new UTF8Encoding(false));
        if (!OperatingSystem.IsWindows()) File.SetUnixFileMode(tmp, UnixFileMode.UserRead | UnixFileMode.UserWrite);
        File.Move(tmp, configPath, overwrite: true);
    }
}
