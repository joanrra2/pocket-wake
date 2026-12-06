using PocketWake.Agent;
using PocketWake.Agent.Core;
using PocketWake.Agent.Platform;
using Microsoft.Extensions.Hosting.WindowsServices;
using Microsoft.Extensions.Logging.EventLog;

// pocketwake-agent [--config <file>]   run (as a Windows service, a systemd service or in a console)
// pocketwake-agent --check [--config <file>]   validate the config file and exit
// pocketwake-agent --example   print an example config
// pocketwake-agent --protect [--config <file>]   Linux: move the password into a systemd credential;
//                                                macOS: into the System keychain (as root)

if (args.Contains("--example"))
{
    Console.WriteLine(new AgentConfig
    {
        Name = "OFFICE-PC",
        Broker = new BrokerConfig { Host = "xxxxxxxx.ala.eu-central-1.emqxsl.com", Username = "office-pc-agent", Password = "change me" },
    }.ToJson());
    return 0;
}

var path = ArgValue("--config") ?? AgentConfig.DefaultPath();
AgentConfig cfg;
try
{
    cfg = AgentConfig.Parse(File.ReadAllText(path));
}
catch (Exception e)
{
    Console.Error.WriteLine($"Can't read {path}: {e.Message}");
    return 2;
}
var credentials = Environment.GetEnvironmentVariable("CREDENTIALS_DIRECTORY");
var errors = cfg.Errors(HostOsInfo.Current(), BrokerSecret.HasCredential(path, credentials));
foreach (var e in errors) Fail($"{path}: {e}");
if (errors.Count > 0) return 2;
if (!OperatingSystem.IsWindows() && (File.GetUnixFileMode(path) & (UnixFileMode.OtherRead | UnixFileMode.GroupRead)) != 0)
    Console.Error.WriteLine($"Warning: {path} holds the broker password and others can read it: chmod 600 {path}");
if (args.Contains("--check"))
{
    var where = !string.IsNullOrEmpty(cfg.Broker.PasswordProtected) ? "encrypted (DPAPI)"
        : string.IsNullOrEmpty(cfg.Broker.Password) ? (OperatingSystem.IsMacOS() ? "in the System keychain" : "in a systemd credential")
        : "in plain text" + (OperatingSystem.IsWindows() ? ", until the service encrypts it on start" : "");
    Console.WriteLine($"{path} is valid: {cfg.Name} on {cfg.Broker.Host}:{cfg.Broker.Port}, commands on {Topics.Set(cfg.Prefix, cfg.Name)}, password {where}");
    return 0;
}
if (args.Contains("--protect"))
{
    if (OperatingSystem.IsWindows())
    {
        Console.Error.WriteLine("--protect is for Linux and macOS; on Windows the service encrypts the password itself when it starts");
        return 2;
    }
    try
    {
        Console.WriteLine(OperatingSystem.IsMacOS() ? BrokerSecret.ProtectWithKeychain(path, cfg) : BrokerSecret.ProtectWithSystemd(path, cfg));
        return 0;
    }
    catch (Exception e) when (e is InvalidOperationException or System.ComponentModel.Win32Exception)
    {
        Console.Error.WriteLine($"Kept the password in {path}: {e.Message}");
        return 3;
    }
}

// Windows service: encrypt a plain password for the account that will decrypt it (LocalSystem).
if (OperatingSystem.IsWindows() && WindowsServiceHelpers.IsWindowsService() && BrokerSecret.Protected(cfg) is { } encrypted)
{
    try
    {
        BrokerSecret.Save(path, encrypted);
        cfg = encrypted; // log in through the decrypted value now, so a problem shows on this start
        Console.WriteLine($"Encrypted the broker password in {path}");
    }
    catch (Exception e) when (e is IOException or UnauthorizedAccessException)
    {
        Fail($"Couldn't encrypt the broker password in {path} (it stays in plain text): {e.Message}");
    }
}

try
{
    cfg = cfg with { Broker = cfg.Broker with { Password = BrokerSecret.Resolve(cfg.Broker, credentials) } };
}
catch (InvalidOperationException e)
{
    Fail($"{path}: {e.Message}");
    return 2;
}

var builder = Host.CreateApplicationBuilder(args);
builder.Services.AddWindowsService(o => o.ServiceName = "PocketWakeAgent");
if (OperatingSystem.IsWindows())
{
    // Event Viewer > Application, under the service's name, with what the agent did (not only warnings).
    builder.Services.Configure<EventLogSettings>(s => { if (OperatingSystem.IsWindows()) s.SourceName = "PocketWakeAgent"; });
    builder.Logging.AddFilter<EventLogLoggerProvider>(level => level >= LogLevel.Information);
}
builder.Services.AddSystemd();
builder.Services.AddSingleton(cfg);
builder.Services.AddSingleton(IPlatform.Current());
builder.Services.AddSingleton(TimeProvider.System);
builder.Services.AddHostedService<AgentWorker>();
await builder.Build().RunAsync();
return 0;

// Before the host runs, the service's errors would go nowhere: also put them in the Event Log.
static void Fail(string message)
{
    Console.Error.WriteLine(message);
    if (!OperatingSystem.IsWindows() || !WindowsServiceHelpers.IsWindowsService()) return;
    try { System.Diagnostics.EventLog.WriteEntry("PocketWakeAgent", message, System.Diagnostics.EventLogEntryType.Error); }
    catch (Exception) { /* no Event Log access: stderr is all there is */ }
}

string? ArgValue(string name)
{
    var i = Array.IndexOf(args, name);
    return i >= 0 && i + 1 < args.Length ? args[i + 1] : null;
}
