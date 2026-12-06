namespace PocketWake.Agent.Core;

/// <summary>
/// The agent's topics, next to the board's <c>&lt;prefix&gt;/wol/&lt;name&gt;/…</c> ones and
/// named after the same PC so the app shows both on one card.
/// </summary>
public static class Topics
{
    public const int MaxNameLength = 64;

    /// <summary>App → agent, QoS 1, never retained: a <see cref="Command"/>.</summary>
    public static string Set(string prefix, string name) => $"{prefix}/pc/{name}/set";

    /// <summary>Agent → app, retained: an <see cref="AgentState"/>; "offline" is the last will.</summary>
    public static string Agent(string prefix, string name) => $"{prefix}/pc/{name}/agent";

    /// <summary>Agent → app, retained: the remote-desktop service, a <see cref="ServiceState"/>.</summary>
    public static string Remote(string prefix, string name) => $"{prefix}/pc/{name}/remote";

    /// <summary>Same rules as the app and the board: a single topic level.</summary>
    public static string? NameError(string? name)
    {
        if (string.IsNullOrEmpty(name)) return "The PC name is empty";
        if (name.Length > MaxNameLength) return $"The PC name is longer than {MaxNameLength} characters";
        if (name.IndexOfAny(['/', '+', '#']) >= 0) return "The PC name can't contain / + or #";
        if (name.Any(char.IsControl)) return "The PC name can't contain control characters";
        return null;
    }

    public static string? PrefixError(string? prefix)
    {
        if (string.IsNullOrEmpty(prefix)) return "The topic prefix is empty";
        if (prefix.StartsWith('/') || prefix.EndsWith('/')) return "The topic prefix can't start or end with /";
        if (prefix.IndexOfAny(['+', '#']) >= 0) return "The topic prefix can't contain + or #";
        return null;
    }
}

/// <summary>Payloads of <see cref="Topics.Agent"/>.</summary>
public static class AgentState
{
    public const string Online = "online";
    public const string Sleeping = "sleeping";
    public const string ShuttingDown = "shutting down";
    public const string Offline = "offline";
}
