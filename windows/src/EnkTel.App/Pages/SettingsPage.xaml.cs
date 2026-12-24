using EnkTel.App.Services;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;
using Velopack;
using Velopack.Sources;
using Windows.Storage.Pickers;

namespace EnkTel.App.Pages;

public sealed partial class SettingsPage : Page
{
    private bool _loading;

    /// <summary>Installed copies update from the GitHub releases page, the same place the APKs come from.</summary>
    public const string UpdateFeed = "https://github.com/Enkinuri666/enktel";

    public SettingsPage() => InitializeComponent();

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        _loading = true;
        var s = AppServices.Settings;
        LiveFormat.SelectedIndex = s.LiveFormat == StreamUrls.LiveFormat.Hls ? 1 : 0;
        HwDecode.IsOn = s.HardwareDecoding;
        Deinterlace.IsOn = s.Deinterlace;
        Caching.Value = s.NetworkCachingMs;
        CachingText.Text = $"{s.NetworkCachingMs / 1000.0:0.0} s. More is steadier on Wi-Fi, less starts faster.";
        AudioLang.Text = s.PreferredAudioLanguage;
        SubLang.Text = s.PreferredSubtitleLanguage;
        HideAdult.IsOn = s.HideAdult;
        PauseWhilePlaying.IsOn = s.PauseDownloadsWhilePlaying;
        AutoUpdate.IsOn = s.CheckForUpdates;
        FolderText.Text = s.DownloadFolder;
        VersionText.Text = $"EnkTel for Windows {typeof(App).Assembly.GetName().Version?.ToString(3)}";
        PlayerText.Text = App.Main?.Player.MediaPlayer != null ? "Player ready." : "The player starts the first time you watch something.";
        _loading = false;
        ShowLine();
    }

    private void ShowLine()
    {
        var line = AppServices.Line;
        var a = AppServices.Account;
        LineServer.Text = line == null ? "Not signed in" : $"Server {line.Server}";
        LineUser.Text = line == null ? "" : $"Username {line.Username}";
        LineStatus.Text = a == null ? "" : string.Join(" · ", new[]
        {
            a.IsActive ? "Active" : a.Status,
            a.Expires is { } exp ? $"until {exp.ToLocalTime():d MMMM yyyy}" : "no end date",
            a.MaxConnections > 0 ? $"{a.ActiveConnections} of {a.MaxConnections} screens in use" : "",
            a.IsTrial ? "trial" : "",
            a.AllowedOutputFormats.Count > 0 ? "streams: " + string.Join(", ", a.AllowedOutputFormats) : "",
        }.Where(x => x.Length > 0));
        var c = AppServices.Catalog?.Current;
        CatalogText.Text = c == null || c.FetchedAt == default ? "" : $"Channel list updated {c.FetchedAt.ToLocalTime():d MMM, HH:mm}. It updates by itself every 12 hours.";
    }

    private void Save() { if (!_loading) AppServices.Store.Save(); }

    private void LiveFormat_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (_loading) return;
        AppServices.Settings.LiveFormat = LiveFormat.SelectedIndex == 1 ? StreamUrls.LiveFormat.Hls : StreamUrls.LiveFormat.Ts;
        Save();
    }

    private void Toggles_Changed(object sender, RoutedEventArgs e)
    {
        if (_loading) return;
        var s = AppServices.Settings;
        var hideBefore = s.HideAdult;
        s.HardwareDecoding = HwDecode.IsOn;
        s.Deinterlace = Deinterlace.IsOn;
        s.HideAdult = HideAdult.IsOn;
        s.PauseDownloadsWhilePlaying = PauseWhilePlaying.IsOn;
        s.CheckForUpdates = AutoUpdate.IsOn;
        Save();
        if (hideBefore != s.HideAdult) AppServices.RebuildSearch();
    }

    private void Caching_Changed(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        if (_loading || CachingText == null) return;
        AppServices.Settings.NetworkCachingMs = (int)e.NewValue;
        CachingText.Text = $"{e.NewValue / 1000.0:0.0} s. More is steadier on Wi-Fi, less starts faster.";
        Save();
    }

    private void Text_LostFocus(object sender, RoutedEventArgs e)
    {
        AppServices.Settings.PreferredAudioLanguage = AudioLang.Text.Trim();
        AppServices.Settings.PreferredSubtitleLanguage = SubLang.Text.Trim();
        Save();
    }

    private async void Folder_Click(object sender, RoutedEventArgs e)
    {
        var picker = new FolderPicker();
        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(App.Main!));
        picker.FileTypeFilter.Add("*");
        var folder = await picker.PickSingleFolderAsync();
        if (folder == null) return;
        AppServices.Settings.DownloadFolder = folder.Path;
        FolderText.Text = folder.Path;
        Save();
    }

    private async void Refresh_Click(object sender, RoutedEventArgs e)
    {
        if (App.Main != null) await App.Main.RefreshCatalogAsync();
        ShowLine();
    }

    private async void Check_Click(object sender, RoutedEventArgs e)
    {
        if (AppServices.Line == null) return;
        try
        {
            AppServices.Account = await AppServices.Client.LoginAsync(AppServices.Line);
            ShowLine();
        }
        catch (XtreamException ex) { LineStatus.Text = ex.Message; }
    }

    private async void SignOut_Click(object sender, RoutedEventArgs e)
    {
        var dialog = new ContentDialog
        {
            XamlRoot = XamlRoot,
            Title = "Sign out of this line?",
            Content = "Your favourites and resume points stay on this PC for when you sign back in. Downloads stay in their folder.",
            PrimaryButtonText = "Sign out",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Close,
        };
        if (await dialog.ShowAsync() == ContentDialogResult.Primary) App.Main?.SignOut();
    }

    private async void Update_Click(object sender, RoutedEventArgs e)
    {
        UpdateButton.IsEnabled = false;
        UpdateBusy.IsActive = true;
        try
        {
            var mgr = new UpdateManager(new GithubSource(UpdateFeed, null, false));
            if (!mgr.IsInstalled) { UpdateText.Text = "This copy wasn't installed with the EnkTel installer, so it can't update itself."; return; }
            var update = await mgr.CheckForUpdatesAsync();
            if (update == null) { UpdateText.Text = "You have the latest version."; return; }
            UpdateText.Text = $"Downloading {update.TargetFullRelease.Version}…";
            await mgr.DownloadUpdatesAsync(update, p => DispatcherQueue.TryEnqueue(() => UpdateText.Text = $"Downloading {update.TargetFullRelease.Version}… {p}%"));
            UpdateText.Text = "Restarting to finish the update…";
            App.Main?.Player.Shutdown();
            mgr.ApplyUpdatesAndRestart(update.TargetFullRelease);
        }
        catch (Exception ex) { UpdateText.Text = "Couldn't check for updates: " + ex.Message; Log.Error("update", ex); }
        finally { UpdateButton.IsEnabled = true; UpdateBusy.IsActive = false; }
    }

    private async void Licences_Click(object sender, RoutedEventArgs e)
    {
        var path = Path.Combine(AppContext.BaseDirectory, "LICENSES.md");
        if (File.Exists(path)) await Windows.System.Launcher.LaunchUriAsync(new Uri(path));
    }

    private async void Logs_Click(object sender, RoutedEventArgs e) =>
        await Windows.System.Launcher.LaunchFolderPathAsync(EnkTel.Core.Library.AppPaths.Logs);
}
