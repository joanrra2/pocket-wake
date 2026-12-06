namespace PocketWake.Agent.Core;

public enum Command { Sleep, Shutdown, RemoteOn, RemoteOff }

public static class Commands
{
    /// <summary>
    /// The only things the agent does. Anything else (and any retained message, see
    /// <see cref="AgentWorker"/>) is ignored: there is no way to run an arbitrary command.
    /// </summary>
    public static Command? Parse(string payload)
    {
        if (payload.Length > 32) return null;
        return payload.Trim().ToLowerInvariant() switch
        {
            "sleep" => Command.Sleep,
            "shutdown" => Command.Shutdown,
            "remote on" => Command.RemoteOn,
            "remote off" => Command.RemoteOff,
            _ => null,
        };
    }
}

/// <summary>Payloads of <see cref="Topics.Remote"/>.</summary>
public enum ServiceState { Running, Stopped, Missing }

public static class ServiceStates
{
    public static string Payload(this ServiceState s) => s switch
    {
        ServiceState.Running => "running",
        ServiceState.Stopped => "stopped",
        _ => "missing",
    };
}
