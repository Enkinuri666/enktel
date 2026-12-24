using EnkTel.Core.Library;

namespace EnkTel.App.Services;

/// <summary>A plain text log in %LOCALAPPDATA%\EnkTel\logs, for support. Never holds the password.</summary>
public static class Log
{
    private static readonly object Gate = new();
    private static string PathFor => System.IO.Path.Combine(AppPaths.Logs, $"enktel-{DateTime.Now:yyyy-MM-dd}.log");

    public static void Info(string msg) => Write("INFO", msg);
    public static void Error(string msg, Exception? e = null) => Write("ERROR", e == null ? msg : $"{msg}: {e}");

    private static void Write(string level, string msg)
    {
        try
        {
            var line = $"{DateTime.Now:HH:mm:ss.fff} {level} {Redact(msg)}{Environment.NewLine}";
            lock (Gate) File.AppendAllText(PathFor, line);
        }
        catch { /* logging must never break the app */ }
    }

    private static string Redact(string s)
    {
        var line = AppServices.Line;
        return line == null ? s : EnkTel.Core.Xtream.StreamUrls.Redact(s, line);
    }
}
