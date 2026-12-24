using System.Text.RegularExpressions;

namespace EnkTel.Core.Setup;

/// <summary>
/// Works out what a subscriber pasted into the sign-in box. A port of the
/// Android apps' data/repo/SetupLink.kt, so the welcome email works the same
/// way on every device:
///
/// - an M3U link with credentials (get.php?username=…&amp;password=…) or a
///   player_api.php link becomes an Xtream line;
/// - a bare server plus typed username and password becomes an Xtream line;
/// - the welcome email's "Username: / Password: / Server:" block, pasted
///   whole, becomes an Xtream line;
/// - username and password with no server use the default EnkTel server.
///
/// It never touches the network; signing in is what checks the line works.
/// </summary>
public static class SetupLink
{
    public abstract record Result;
    public sealed record Xtream(string Server, string Username, string Password) : Result;
    public sealed record NeedsCredentials(string Server) : Result;
    public sealed record Unrecognised(string Reason) : Result;

    private static readonly string[] Credentialled = { "get.php", "player_api.php", "panel_api.php", "xmltv.php" };
    private static readonly string[] UserLabels = { "username", "user name", "user", "login" };
    private static readonly string[] PassLabels = { "password", "pass", "pwd" };
    private static readonly string[] ServerLabels = { "server address", "server url", "server", "host", "portal", "url", "dns" };

    public static Result Parse(string raw, string typedUser = "", string typedPass = "", string defaultServer = "")
    {
        var text = (raw ?? "").Trim();
        typedUser = (typedUser ?? "").Trim();
        typedPass = (typedPass ?? "").Trim();
        if (text.Length == 0 && typedUser.Length == 0)
            return new Unrecognised("Paste the link or details your provider sent you.");

        var (lUser, lPass, lServer) = ReadLabelled(text);
        var url = FirstUrl(text);
        var user = typedUser.Length > 0 ? typedUser : lUser;
        var pass = typedPass.Length > 0 ? typedPass : lPass;

        if (url != null && IsCredentialled(url))
        {
            var q = Query(url);
            var u = user.Length > 0 ? user : q.GetValueOrDefault("username", "");
            var p = pass.Length > 0 ? pass : q.GetValueOrDefault("password", "");
            var server = NormalizeServer(url);
            return u.Length > 0 && p.Length > 0 ? new Xtream(server, u, p) : new NeedsCredentials(server);
        }

        string? srv = url != null ? NormalizeServer(url) : (lServer.Length > 0 ? NormalizeServer(lServer) : null);
        if (srv != null)
            return user.Length > 0 && pass.Length > 0 ? new Xtream(srv, user, pass) : new NeedsCredentials(srv);

        // A bare username/password pair typed without a server, or "user pass" pasted.
        if (user.Length == 0 && pass.Length == 0 && text.Length > 0 && !text.Contains("://"))
        {
            var bits = text.Split(new[] { ' ', '\t', '\n', '\r' }, StringSplitOptions.RemoveEmptyEntries);
            if (bits.Length == 2) { user = bits[0]; pass = bits[1]; }
        }
        if (user.Length > 0 && pass.Length > 0 && defaultServer.Length > 0)
            return new Xtream(NormalizeServer(defaultServer), user, pass);

        return new Unrecognised("That doesn't look like a link from your provider. Paste the whole line, starting with http.");
    }

    /// <summary>Scheme, host and port only, with http:// assumed when none is given.</summary>
    public static string NormalizeServer(string s)
    {
        var t = s.Trim();
        if (!t.Contains("://")) t = "http://" + t;
        if (!Uri.TryCreate(t, UriKind.Absolute, out var u)) return t.TrimEnd('/');
        var port = u.IsDefaultPort ? "" : $":{u.Port}";
        return $"{u.Scheme}://{u.Host}{port}";
    }

    private static bool IsCredentialled(string url)
    {
        var path = url.Split('?')[0].ToLowerInvariant();
        return Credentialled.Any(c => path.EndsWith("/" + c) || path.EndsWith(c));
    }

    private static string? FirstUrl(string text)
    {
        var m = Regex.Match(text, @"https?://[^\s<>""']+", RegexOptions.IgnoreCase);
        if (m.Success) return m.Value.TrimEnd('.', ',', ')', ';');
        // host:port with no scheme on a line of its own
        foreach (var line in text.Split('\n'))
        {
            var l = line.Trim();
            if (Regex.IsMatch(l, @"^[a-z0-9.-]+\.[a-z]{2,}(:\d+)?(/\S*)?$", RegexOptions.IgnoreCase)) return "http://" + l;
        }
        return null;
    }

    private static Dictionary<string, string> Query(string url)
    {
        var d = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase);
        var i = url.IndexOf('?');
        if (i < 0) return d;
        foreach (var pair in url[(i + 1)..].Split('&', StringSplitOptions.RemoveEmptyEntries))
        {
            var kv = pair.Split('=', 2);
            var k = Uri.UnescapeDataString(kv[0].Replace('+', ' '));
            var v = kv.Length > 1 ? Uri.UnescapeDataString(kv[1].Replace('+', ' ')) : "";
            d.TryAdd(k, v);
        }
        return d;
    }

    private static (string User, string Pass, string Server) ReadLabelled(string text)
    {
        string user = "", pass = "", server = "";
        foreach (var line in text.Split('\n'))
        {
            var t = line.Trim();
            if (t.Length == 0) continue;
            var cut = t.IndexOfAny(new[] { ':', '=' });
            if (cut <= 0) continue;
            var label = t[..cut].Trim().ToLowerInvariant().TrimEnd('*', '-', '•', ' ');
            var value = t[(cut + 1)..].Trim();
            if (value.Length == 0) continue;
            if (user.Length == 0 && UserLabels.Contains(label)) user = value;
            else if (pass.Length == 0 && PassLabels.Contains(label)) pass = value;
            else if (server.Length == 0 && ServerLabels.Contains(label)) server = value;
        }
        return (user, pass, server);
    }
}
