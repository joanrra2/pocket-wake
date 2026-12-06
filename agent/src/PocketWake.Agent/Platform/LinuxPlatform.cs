using System.Diagnostics;
using System.Runtime.Versioning;
using PocketWake.Agent.Core;

namespace PocketWake.Agent.Platform;

/// <summary>Runs as a systemd service (root), using systemctl for power and services.</summary>
[SupportedOSPlatform("linux")]
public sealed class LinuxPlatform : IPlatform
{
    public TimeSpan AfterSleepDelay => TimeSpan.FromSeconds(20);

    public void Sleep() => Systemctl("suspend");

    public void Shutdown() => Systemctl("poweroff");

    public ServiceState ServiceState(string service)
    {
        var (code, output) = Run("systemctl", "show", "--property=LoadState,ActiveState", "--", service);
        if (code != 0 || output.Contains("LoadState=not-found")) return Core.ServiceState.Missing;
        return output.Contains("ActiveState=active") ? Core.ServiceState.Running : Core.ServiceState.Stopped;
    }

    public async Task StartServiceAsync(string service, TimeSpan timeout, CancellationToken ct)
    {
        Systemctl("start", "--", service);
        await WaitFor(service, Core.ServiceState.Running, timeout, ct);
    }

    public async Task StopServiceAsync(string service, TimeSpan timeout, CancellationToken ct)
    {
        Systemctl("stop", "--", service);
        await WaitFor(service, Core.ServiceState.Stopped, timeout, ct);
    }

    public IEnumerable<string> CommandLines()
    {
        var lines = new List<string>();
        foreach (var dir in Directory.EnumerateDirectories("/proc"))
        {
            if (!int.TryParse(Path.GetFileName(dir), out _)) continue;
            try
            {
                // Arguments are separated by NULs, which SessionDetector splits on.
                lines.Add(File.ReadAllText(Path.Combine(dir, "cmdline")));
            }
            catch (IOException) { } // the process ended
            catch (UnauthorizedAccessException) { }
        }
        return lines;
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

    private static void Systemctl(params string[] args)
    {
        var (code, output) = Run("systemctl", args);
        if (code != 0) throw new InvalidOperationException($"systemctl {string.Join(' ', args)} failed: {output.Trim()}");
    }

    private static (int Code, string Output) Run(string file, params string[] args)
    {
        var psi = new ProcessStartInfo(file) { RedirectStandardOutput = true, RedirectStandardError = true, UseShellExecute = false };
        foreach (var a in args) psi.ArgumentList.Add(a);
        using var p = Process.Start(psi) ?? throw new InvalidOperationException($"Couldn't start {file}");
        var output = p.StandardOutput.ReadToEnd() + p.StandardError.ReadToEnd();
        p.WaitForExit();
        return (p.ExitCode, output);
    }
}
