using System.Text;

namespace EnkTel.Core.Util;

/// <summary>
/// Turns a film or episode title from the panel into a name Windows will
/// accept. Panel titles carry ':' '?' '"' '|' and the like, sometimes end in a
/// dot or space (which NTFS silently strips, so the file can then not be
/// found again), and occasionally are exactly a DOS device name such as
/// "CON" or "NUL", which Windows refuses outright.
/// </summary>
public static class SafeFileName
{
    private static readonly HashSet<string> Reserved = new(StringComparer.OrdinalIgnoreCase)
    {
        "CON", "PRN", "AUX", "NUL",
        "COM1", "COM2", "COM3", "COM4", "COM5", "COM6", "COM7", "COM8", "COM9",
        "LPT1", "LPT2", "LPT3", "LPT4", "LPT5", "LPT6", "LPT7", "LPT8", "LPT9",
    };

    public static string Make(string? title, string extension, int maxLength = 150)
    {
        var sb = new StringBuilder();
        foreach (var c in title ?? string.Empty)
        {
            if (c < 32 || c is '<' or '>' or ':' or '"' or '/' or '\\' or '|' or '?' or '*') sb.Append(' ');
            else sb.Append(c);
        }
        var name = string.Join(' ', sb.ToString().Split(' ', StringSplitOptions.RemoveEmptyEntries));
        name = name.TrimEnd('.', ' ').TrimStart('.', ' ');
        if (name.Length > maxLength) name = name[..maxLength].TrimEnd('.', ' ');
        if (name.Length == 0) name = "EnkTel download";
        var stem = name.Split('.')[0];
        if (Reserved.Contains(stem)) name = "_" + name;

        var ext = (extension ?? string.Empty).Trim().TrimStart('.').ToLowerInvariant();
        foreach (var c in ext)
        {
            if (!char.IsAsciiLetterOrDigit(c)) { ext = "mp4"; break; }
        }
        if (ext.Length is 0 or > 5) ext = "mp4";
        return $"{name}.{ext}";
    }
}
