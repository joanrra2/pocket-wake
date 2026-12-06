using System.Text.Json;
using System.Text.Json.Serialization;

namespace PocketWake.Agent.Core;

public sealed record BrokerConfig
{
    public string Host { get; init; } = "";
    public int Port { get; init; } = 8883;
    public string Username { get; init; } = "";
    public string Password { get; init; } = "";

    /// <summary>Windows: the password encrypted with DPAPI (see <see cref="BrokerSecret"/>).</summary>
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public string? PasswordProtected { get; init; }

    // Records print every property in ToString(): never the password, should a config end up in a log.
    private bool PrintMembers(System.Text.StringBuilder b)
    {
        b.Append($"Host = {Host}, Port = {Port}, Username = {Username}, Password = ").Append(Password.Length > 0 ? "***" : "(empty)")
            .Append(", PasswordProtected = ").Append(string.IsNullOrEmpty(PasswordProtected) ? "(none)" : "***");
        return true;
    }
}

/// <summary>
/// The remote-desktop app whose service the agent reports and, "on demand", starts and stops.
/// RustDesk by default; any other app with a Windows service, systemd unit or launchd
/// daemon works by naming it in <see cref="Service"/>.
/// </summary>
public sealed record RemoteConfig
{
    /// <summary>"rustdesk" (default) fills in the two fields below; anything else is shown as is.</summary>
    public string Provider { get; init; } = RemoteProviders.RustDesk;

    /// <summary>Windows service, systemd unit or launchd label. Empty: the provider's default.</summary>
    public string Service { get; init; } = "";

    /// <summary>
    /// Words of the command line of a process the app runs only while someone is connected
    /// (see <see cref="SessionDetector"/>). Empty: the provider's default; "none": the agent
    /// can't tell, so it never stops the service on a timer (see <see cref="OnDemandPolicy"/>).
    /// </summary>
    public string SessionMatch { get; init; } = "";

    public bool OnDemand { get; init; }
    public int IdleMinutes { get; init; } = 30;

    /// <summary>
    /// Seconds to wait after starting the service before telling the app it runs: the app
    /// opens the session then, and the remote-desktop app needs a moment to come online
    /// (RustDesk registers with its ID server). Empty: the provider's default.
    /// </summary>
    [JsonIgnore(Condition = JsonIgnoreCondition.WhenWritingNull)]
    public int? ReadySeconds { get; init; }
}

public sealed record AgentConfig
{
    /// <summary>The PC's name on the board, case-sensitive: the app puts both on one card.</summary>
    public string Name { get; init; } = "";
    public string Prefix { get; init; } = "sinkhole";
    public BrokerConfig Broker { get; init; } = new();
    public RemoteConfig Remote { get; init; } = new();
    public bool AllowSleep { get; init; } = true;
    public bool AllowShutdown { get; init; } = true;

    private static readonly JsonSerializerOptions Json = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        PropertyNameCaseInsensitive = true,
        ReadCommentHandling = JsonCommentHandling.Skip,
        AllowTrailingCommas = true,
        WriteIndented = true,
    };

    public static AgentConfig Parse(string json) =>
        JsonSerializer.Deserialize<AgentConfig>(json, Json) ?? throw new JsonException("The config file is empty");

    public string ToJson() => JsonSerializer.Serialize(this, Json);

    public static string DefaultPath() => OperatingSystem.IsWindows()
        ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.CommonApplicationData), "PocketWake", "agent.json")
        : "/etc/pocket-wake/agent.json";

    /// <summary>Everything wrong with the config; empty when it can be used.</summary>
    /// <param name="os">The system it is checked for (service names, DPAPI).</param>
    /// <param name="hasCredential">A systemd credential or the keychain holds the password (Linux, macOS; see <see cref="BrokerSecret"/>).</param>
    public IReadOnlyList<string> Errors(HostOs os, bool hasCredential = false)
    {
        var windows = os == HostOs.Windows;
        var e = new List<string>();
        if (Topics.NameError(Name) is { } n) e.Add(n);
        if (Topics.PrefixError(Prefix) is { } p) e.Add(p);
        if (string.IsNullOrWhiteSpace(Broker.Host)) e.Add("broker.host is empty");
        else if (Broker.Host.Contains("://") || Broker.Host.Contains(':')) e.Add("broker.host is the host name only, without mqtts:// or a port");
        if (Broker.Port is < 1 or > 65535) e.Add("broker.port must be 1-65535");
        if (string.IsNullOrEmpty(Broker.Username)) e.Add("broker.username is empty (use a login for this agent only)");
        var encrypted = !string.IsNullOrEmpty(Broker.PasswordProtected);
        if (encrypted && !windows) e.Add("broker.passwordProtected only works on Windows: put the password in broker.password");
        if (string.IsNullOrEmpty(Broker.Password) && !encrypted && !hasCredential) e.Add("broker.password is empty");
        if (Broker.Host.StartsWith("xxxxxxxx", StringComparison.Ordinal) || Broker.Password == "change me")
            e.Add("Still the example: fill in your broker's host and this agent's password");
        if (Remote.IdleMinutes is < 1 or > 24 * 60) e.Add("remote.idleMinutes must be 1-1440");
        if (Remote.ReadySeconds is < 0 or > 120) e.Add("remote.readySeconds must be 0-120");
        if (Remote.OnDemand && RemoteProviders.ServiceName(Remote, os).Length == 0)
            e.Add($"remote.service is needed for \"{Remote.Provider}\": its Windows service, systemd unit or launchd label");
        return e;
    }
}

public static class RemoteProviders
{
    public const string RustDesk = "rustdesk";
    public const string NoSessionMatch = "none";

    public static bool IsRustDesk(RemoteConfig r) =>
        string.Equals(r.Provider.Trim(), RustDesk, StringComparison.OrdinalIgnoreCase);

    /// <summary>
    /// RustDesk's installer names its service "RustDesk" on Windows, "rustdesk" on Linux, and
    /// its launchd daemon "com.carriez.RustDesk_service" on macOS.
    /// </summary>
    public static string ServiceName(RemoteConfig r, HostOs os) =>
        r.Service.Trim() is { Length: > 0 } s ? s
        : !IsRustDesk(r) ? ""
        : os switch { HostOs.Windows => "RustDesk", HostOs.MacOS => "com.carriez.RustDesk_service", _ => "rustdesk" };

    /// <summary>
    /// RustDesk needs several seconds after its service starts before its ID is online
    /// (measured: a connection right away fails with "offline", one 10 s later works).
    /// </summary>
    public static TimeSpan ReadyDelay(RemoteConfig r) =>
        TimeSpan.FromSeconds(r.ReadySeconds ?? (IsRustDesk(r) ? 15 : 0));

    /// <summary>RustDesk runs its connection manager (<c>rustdesk --cm</c>) while a peer is connected.</summary>
    public static string? SessionMatch(RemoteConfig r)
    {
        var m = r.SessionMatch.Trim();
        if (string.Equals(m, NoSessionMatch, StringComparison.OrdinalIgnoreCase)) return null;
        if (m.Length > 0) return m;
        return IsRustDesk(r) ? "rustdesk --cm" : null;
    }
}
