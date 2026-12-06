using System.ComponentModel;
using System.Diagnostics;
using System.Management;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.ServiceProcess;
using PocketWake.Agent.Core;

namespace PocketWake.Agent.Platform;

/// <summary>Runs as a Windows service under LocalSystem, which may sleep and shut down the PC.</summary>
[SupportedOSPlatform("windows")]
public sealed partial class WindowsPlatform : IPlatform
{
    [LibraryImport("powrprof.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static partial bool SetSuspendState(
        [MarshalAs(UnmanagedType.Bool)] bool hibernate,
        [MarshalAs(UnmanagedType.Bool)] bool forceCritical,
        [MarshalAs(UnmanagedType.Bool)] bool disableWakeEvent);

    public TimeSpan AfterSleepDelay => TimeSpan.FromSeconds(5);

    public void Sleep()
    {
        // Sleep, not hibernate; wake events stay on so Wake-on-LAN still works.
        if (!SetSuspendState(false, false, false)) throw new Win32Exception(Marshal.GetLastWin32Error());
    }

    public void Shutdown()
    {
        using var p = Process.Start(new ProcessStartInfo("shutdown.exe", "/s /t 0 /d p:0:0")
        {
            UseShellExecute = false,
            CreateNoWindow = true,
        }) ?? throw new InvalidOperationException("Couldn't start shutdown.exe");
    }

    public ServiceState ServiceState(string service)
    {
        try
        {
            using var sc = new ServiceController(service);
            return sc.Status == ServiceControllerStatus.Running ? Core.ServiceState.Running : Core.ServiceState.Stopped;
        }
        catch (InvalidOperationException)
        {
            return Core.ServiceState.Missing; // not installed
        }
    }

    public Task StartServiceAsync(string service, TimeSpan timeout, CancellationToken ct) => Task.Run(() =>
    {
        using var sc = new ServiceController(service);
        if (sc.Status is ServiceControllerStatus.Running or ServiceControllerStatus.StartPending) { }
        else sc.Start();
        sc.WaitForStatus(ServiceControllerStatus.Running, timeout);
    }, ct);

    public Task StopServiceAsync(string service, TimeSpan timeout, CancellationToken ct) => Task.Run(() =>
    {
        using var sc = new ServiceController(service);
        if (sc.Status is ServiceControllerStatus.Stopped or ServiceControllerStatus.StopPending) { }
        else sc.Stop();
        sc.WaitForStatus(ServiceControllerStatus.Stopped, timeout);
    }, ct);

    public IEnumerable<string> CommandLines()
    {
        // Command lines of other sessions' processes need WMI (the service runs in session 0).
        var lines = new List<string>();
        using var searcher = new ManagementObjectSearcher("SELECT CommandLine FROM Win32_Process");
        using var results = searcher.Get();
        foreach (var o in results)
        {
            using (o)
            {
                if (o["CommandLine"] is string cmd) lines.Add(cmd);
            }
        }
        return lines;
    }
}
