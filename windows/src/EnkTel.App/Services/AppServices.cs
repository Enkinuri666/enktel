using System.Security.Cryptography;
using System.Text;
using EnkTel.Core.Downloads;
using EnkTel.Core.Epg;
using EnkTel.Core.Library;
using EnkTel.Core.Search;
using EnkTel.Core.Xtream;

namespace EnkTel.App.Services;

/// <summary>
/// The app's shared state: the signed-in line and everything built on it.
/// One line at a time; signing out clears it all.
/// </summary>
public static class AppServices
{
    /// <summary>
    /// The EnkTel panel, used when a subscriber types a username and password
    /// with no server. Same default as the Android apps' DefaultLine.
    /// </summary>
    public const string DefaultServer = "https://x-api.cc";

    public static SettingsStore Store { get; } = new(Protect, Unprotect);
    public static AppSettings Settings => Store.Settings;

    private static HttpClient? _http;
    public static HttpClient Http => _http ??= XtreamClient.CreateHttpClient(Settings.UserAgent);
    /// <summary>Downloads get their own client: no overall timeout, a film takes as long as it takes.</summary>
    private static HttpClient? _downloadHttp;

    public static XtreamClient Client { get; } = new(Http);
    public static XtreamLine? Line { get; private set; }
    public static AccountInfo? Account { get; set; }
    public static Catalog? Catalog { get; private set; }
    public static UserData? User { get; private set; }
    public static GuideService Guide { get; } = new(Client);
    public static SearchIndex Search { get; } = new();
    public static DownloadManager? Downloads { get; private set; }

    public static event EventHandler? CatalogChanged;

    public static void SignIn(XtreamLine line, AccountInfo account)
    {
        Store.SaveLine(line);
        Open(line);
        Account = account;
    }

    /// <summary>Opens a saved line: cache first, network refresh after.</summary>
    public static void Open(XtreamLine line)
    {
        Line = line;
        Catalog = new Catalog(Client, line);
        Catalog.Changed += (_, _) =>
        {
            Search.Build(Catalog.Current, Settings.HideAdult, (k, id) => Catalog.CategoryName(k, id));
            CatalogChanged?.Invoke(null, EventArgs.Empty);
        };
        User = new UserData(line.Key);
        Guide.Clear();
        _downloadHttp ??= XtreamClient.CreateHttpClient(Settings.UserAgent, Timeout.InfiniteTimeSpan);
        Downloads ??= new DownloadManager(_downloadHttp, () => Settings.DownloadFolder, s => StreamUrls.Redact(s, line));
    }

    public static void SignOut()
    {
        Store.ForgetLine();
        Line = null;
        Account = null;
        Catalog = null;
        User = null;
        Guide.Clear();
    }

    public static void RebuildSearch()
    {
        if (Catalog != null) Search.Build(Catalog.Current, Settings.HideAdult, (k, id) => Catalog.CategoryName(k, id));
    }

    public static TimeZoneInfo? PanelZone
    {
        get
        {
            var tz = Account?.ServerTimezone;
            if (string.IsNullOrWhiteSpace(tz)) return null;
            try { return TimeZoneInfo.FindSystemTimeZoneById(tz); } catch { return null; }
        }
    }

    // DPAPI, tied to this Windows user: the saved file alone does not reveal the password.
    private static string Protect(string s) =>
        Convert.ToBase64String(ProtectedData.Protect(Encoding.UTF8.GetBytes(s), Entropy, DataProtectionScope.CurrentUser));

    private static string Unprotect(string s) =>
        Encoding.UTF8.GetString(ProtectedData.Unprotect(Convert.FromBase64String(s), Entropy, DataProtectionScope.CurrentUser));

    private static readonly byte[] Entropy = Encoding.UTF8.GetBytes("EnkTel.Windows.Line.v1");
}
