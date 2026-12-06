namespace PocketWake.Agent.Core;

/// <summary>
/// "On demand": the remote-desktop service runs only while it's wanted. It is stopped when
/// the agent starts (so a boot leaves it off), started by "remote on", and stopped again
/// once nobody has used it for <see cref="Idle"/>.
///
/// "Used" means a session is open, when the agent can tell (<c>remote.sessionMatch</c>),
/// counted from the last "remote on". Without session detection the service is never
/// stopped on a timer, since someone might still be connected: only "remote off", an agent
/// restart or the next boot stop it.
/// </summary>
public sealed class OnDemandPolicy(TimeSpan idle, bool canDetectSessions)
{
    public TimeSpan Idle { get; } = idle;
    public bool CanDetectSessions { get; } = canDetectSessions;
    private DateTimeOffset _lastUse = DateTimeOffset.MinValue;

    /// <summary>"remote on" arrived: counts as use, so the idle time starts again.</summary>
    public void Requested(DateTimeOffset now) => _lastUse = now;

    /// <summary>True when the service should be stopped now.</summary>
    public bool ShouldStop(DateTimeOffset now, ServiceState state, bool sessionOpen)
    {
        if (state != ServiceState.Running || !CanDetectSessions) return false;
        if (sessionOpen)
        {
            _lastUse = now;
            return false;
        }
        return now - _lastUse >= Idle;
    }
}
