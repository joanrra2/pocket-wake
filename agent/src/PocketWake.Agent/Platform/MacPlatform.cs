using System.Diagnostics;
using System.Runtime.Versioning;
using PocketWake.Agent.Core;

namespace PocketWake.Agent.Platform;

/// <summary>
/// Experimental: runs as a launchd daemon (root), using <c>pmset</c> and <c>shutdown</c> for
/// power and <c>launchctl</c> for the remote-desktop service. A service is a launchd label
/// whose plist is in /Library/LaunchDaemons (RustDesk: <c>com.carriez.RustDesk_service</c>).
/// </summary>
[SupportedOSPlatform("macos")]
public sealed class MacPlatform : IPlatform
{
    public const string DaemonsDir = "/Library/LaunchDaemons";

    // pmset returns at once and the Mac sleeps a moment later, as on Linux.
    public TimeSpan AfterSleepDelay => TimeSpan.FromSeconds(20);

    public void Sleep() => Check("pmset", "sleepnow");

    public void Shutdown() => Check("shutdown", "-h", "now");

    public static string Plist(string label) => Path.Combine(DaemonsDir, label + ".plist");

    /// <summary>
    /// Missing: no plist for the label. Stopped: the plist is there but launchd hasn't loaded
    /// it (the agent unloads it to stop it) or its process isn't running.
    /// </summary>
    public ServiceState ServiceState(string service)
    {
        if (!File.Exists(Plist(service))) return Core.ServiceState.Missing;
        var (code, output) = Run("launchctl", "print", $"system/{service}");
        return code == 0 && Launchctl.IsRunning(output) ? Core.ServiceState.Running : Core.ServiceState.Stopped;
    }

    public async Task StartServiceAsync(string service, TimeSpan timeout, CancellationToken ct)
    {
        // Load it if the agent unloaded it to stop it, then start it (a no-op when it already runs).
        if (Run("launchctl", "print", $"system/{service}").Code != 0)
            Check("launchctl", "bootstrap", "system", Plist(service));
        Check("launchctl", "kickstart", $"system/{service}");
        await WaitFor(service, Core.ServiceState.Running, timeout, ct);
    }

    public async Task StopServiceAsync(string service, TimeSpan timeout, CancellationToken ct)
    {
        // Unload rather than kill: launchd would restart a KeepAlive service straight away.
        Check("launchctl", "bootout", $"system/{service}");
        await WaitFor(service, Core.ServiceState.Stopped, timeout, ct);
    }

    /// <summary>One line per process; macOS's ps doesn't quote, so paths with spaces split.</summary>
    public IEnumerable<string> CommandLines()
    {
        var (code, output) = Run("ps", "-axww", "-o", "args=");
        return code == 0 ? output.Split('\n', StringSplitOptions.RemoveEmptyEntries) : [];
    }

    private async Task WaitFor(string service, ServiceState want, TimeSpan timeout, CancellationToken ct)
    {
        var until = DateTime.UtcNow + timeout;
        while (ServiceState(service) != want)
        {
            if (DateTime.UtcNow > until) throw new TimeoutException($"{service} didn't reach {want.Payload()}");
            await Task.Delay(500, ct);
        }
    }

    private static void Check(string file, params string[] args)
    {
        var (code, output) = Run(file, args);
        if (code != 0) throw new InvalidOperationException($"{file} {string.Join(' ', args)} failed: {output.Trim()}");
    }

    internal static (int Code, string Output) Run(string file, params string[] args)
    {
        var psi = new ProcessStartInfo(file) { RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false };
        foreach (var a in args) psi.ArgumentList.Add(a);
        using var p = Process.Start(psi) ?? throw new InvalidOperationException($"Couldn't start {file}");
        var stderr = p.StandardError.ReadToEndAsync();
        var output = p.StandardOutput.ReadToEnd() + stderr.Result;
        p.WaitForExit();
        return (p.ExitCode, output);
    }
}

/// <summary>Reading launchctl's output (no macOS needed, so it is tested everywhere).</summary>
internal static class Launchctl
{
    /// <summary>launchctl print's "state = running" line, the only one with that exact text.</summary>
    public static bool IsRunning(string print) =>
        print.Split('\n').Any(l => l.Trim() == "state = running");
}
