using PocketWake.Agent.Core;

namespace PocketWake.Agent.Platform;

/// <summary>What the agent needs from the operating system.</summary>
public interface IPlatform
{
    /// <summary>Sleeps the PC. On Windows this returns once the PC has woken up again.</summary>
    void Sleep();

    void Shutdown();

    ServiceState ServiceState(string service);

    /// <summary>Starts the service and waits (up to <paramref name="timeout"/>) for it to run.</summary>
    Task StartServiceAsync(string service, TimeSpan timeout, CancellationToken ct);

    Task StopServiceAsync(string service, TimeSpan timeout, CancellationToken ct);

    /// <summary>Command lines of all running processes (for <see cref="SessionDetector"/>).</summary>
    IEnumerable<string> CommandLines();

    /// <summary>
    /// After <see cref="Sleep"/>, how long to wait before reconnecting: Linux suspends a
    /// moment after <c>systemctl suspend</c> returns (macOS after <c>pmset sleepnow</c>),
    /// Windows only returns after waking up.
    /// </summary>
    TimeSpan AfterSleepDelay { get; }

    public static IPlatform Current() => OperatingSystem.IsWindows() ? new WindowsPlatform()
        : OperatingSystem.IsLinux() ? new LinuxPlatform()
        : OperatingSystem.IsMacOS() ? new MacPlatform()
        : throw new PlatformNotSupportedException("The agent runs on Windows, Linux and macOS");
}
