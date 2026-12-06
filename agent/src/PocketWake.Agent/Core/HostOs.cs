namespace PocketWake.Agent.Core;

/// <summary>The operating system a config is checked for (service names, where the password lives).</summary>
public enum HostOs
{
    Windows,
    Linux,
    MacOS,
}

public static class HostOsInfo
{
    public static HostOs Current() =>
        OperatingSystem.IsWindows() ? HostOs.Windows : OperatingSystem.IsMacOS() ? HostOs.MacOS : HostOs.Linux;
}
