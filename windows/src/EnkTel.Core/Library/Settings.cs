using EnkTel.Core.Xtream;

namespace EnkTel.Core.Library;

public sealed class AppSettings
{
    public StreamUrls.LiveFormat LiveFormat { get; set; } = StreamUrls.LiveFormat.Ts;
    /// <summary>D3D11 hardware decoding. Off only for a GPU driver that shows green frames.</summary>
    public bool HardwareDecoding { get; set; } = true;
    /// <summary>Network cache in milliseconds. libVLC's 1 s default is short for IPTV over Wi-Fi.</summary>
    public int NetworkCachingMs { get; set; } = 3000;
    public bool Deinterlace { get; set; } = true;
    public bool HideAdult { get; set; } = true;
    public string UserAgent { get; set; } = XtreamClient.DefaultUserAgent;
    public string DownloadFolder { get; set; } = AppPaths.DefaultDownloads;
    public string PreferredAudioLanguage { get; set; } = "hrv,hr,srp,sr,bos,bs,eng,en";
    public string PreferredSubtitleLanguage { get; set; } = "";
    public int Volume { get; set; } = 80;
    public bool CheckForUpdates { get; set; } = true;
    public bool PauseDownloadsWhilePlaying { get; set; } = true;
}

/// <summary>
/// The signed-in line. The password is passed through a protector supplied by
/// the app (Windows DPAPI, tied to this Windows user) before it is written,
/// so the file alone does not give the line away.
/// </summary>
public sealed class SavedLine
{
    public string Server { get; set; } = "";
    public string Username { get; set; } = "";
    public string ProtectedPassword { get; set; } = "";
    public string Name { get; set; } = "";
}

public sealed class SettingsStore
{
    private readonly string _settingsPath = Path.Combine(AppPaths.Data, "settings.json");
    private readonly string _linePath = Path.Combine(AppPaths.Data, "line.json");
    private readonly Func<string, string> _protect;
    private readonly Func<string, string> _unprotect;

    public AppSettings Settings { get; }

    public SettingsStore(Func<string, string>? protect = null, Func<string, string>? unprotect = null)
    {
        _protect = protect ?? (s => s);
        _unprotect = unprotect ?? (s => s);
        Settings = JsonStore.Load<AppSettings>(_settingsPath) ?? new AppSettings();
    }

    public void Save() => JsonStore.Save(_settingsPath, Settings);

    public XtreamLine? LoadLine()
    {
        var s = JsonStore.Load<SavedLine>(_linePath);
        if (s == null || s.Server.Length == 0 || s.Username.Length == 0) return null;
        try { return new XtreamLine(s.Server, s.Username, _unprotect(s.ProtectedPassword)); }
        catch { return null; }
    }

    public void SaveLine(XtreamLine line, string name = "EnkTel") =>
        JsonStore.Save(_linePath, new SavedLine { Server = line.Server, Username = line.Username, ProtectedPassword = _protect(line.Password), Name = name });

    public void ForgetLine()
    {
        try { File.Delete(_linePath); } catch (IOException) { }
    }
}
