namespace PocketWake.Agent.Core;

/// <summary>
/// Tells whether a remote session is open from the command lines of running processes.
/// <c>remote.sessionMatch</c> is a list of words that must all be whole arguments of one
/// command line; a word also matches a program path by its file name ("rustdesk" matches
/// <c>"C:\Program Files\RustDesk\RustDesk.exe"</c>). RustDesk's default is
/// <c>rustdesk --cm</c>: its connection manager runs only while a peer is connected.
/// </summary>
public static class SessionDetector
{
    public static bool IsOpen(IEnumerable<string> commandLines, string match)
    {
        var words = match.Split(' ', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
        if (words.Length == 0) return false;
        foreach (var cmd in commandLines)
        {
            var args = Split(cmd);
            if (words.All(w => args.Any(a => Matches(a, w)))) return true;
        }
        return false;
    }

    private static bool Matches(string arg, string word)
    {
        if (string.Equals(arg, word, StringComparison.OrdinalIgnoreCase)) return true;
        var file = arg.Replace('\\', '/');
        file = file[(file.LastIndexOf('/') + 1)..];
        if (string.Equals(file, word, StringComparison.OrdinalIgnoreCase)) return true;
        var dot = file.LastIndexOf('.');
        return dot > 0 && string.Equals(file[..dot], word, StringComparison.OrdinalIgnoreCase);
    }

    /// <summary>Splits on whitespace, keeping double-quoted parts (Windows paths with spaces) whole.</summary>
    internal static List<string> Split(string cmd)
    {
        var args = new List<string>();
        var cur = new System.Text.StringBuilder();
        var quoted = false;
        foreach (var c in cmd)
        {
            if (c == '"') { quoted = !quoted; continue; }
            if (!quoted && (char.IsWhiteSpace(c) || c == '\0'))
            {
                if (cur.Length > 0) { args.Add(cur.ToString()); cur.Clear(); }
                continue;
            }
            cur.Append(c);
        }
        if (cur.Length > 0) args.Add(cur.ToString());
        return args;
    }
}
