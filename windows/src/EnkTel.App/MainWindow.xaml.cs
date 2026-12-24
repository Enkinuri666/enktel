using EnkTel.App.Pages;
using EnkTel.App.Services;
using EnkTel.Core.Search;
using EnkTel.Core.Xtream;
using Microsoft.UI;
using Microsoft.UI.Windowing;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Navigation;
using Windows.System;

namespace EnkTel.App;

public sealed partial class MainWindow : Window
{
    private CancellationTokenSource? _refresh;

    public MainWindow()
    {
        InitializeComponent();
        ExtendsContentIntoTitleBar = true;
        SetTitleBar(AppTitleBar);
        SystemBackdrop = new MicaBackdrop();
        AppWindow.SetIcon(Path.Combine(AppContext.BaseDirectory, "Assets", "enktel.ico"));
        AppWindow.TitleBar.PreferredHeightOption = TitleBarHeightOption.Tall;
        AppWindow.TitleBar.ButtonBackgroundColor = Colors.Transparent;
        AppWindow.TitleBar.ButtonInactiveBackgroundColor = Colors.Transparent;
        ResizeToFit();

        var find = new KeyboardAccelerator { Key = VirtualKey.F, Modifiers = VirtualKeyModifiers.Control };
        find.Invoked += (_, e) => { if (SearchBox.Visibility == Visibility.Visible) { SearchBox.Focus(FocusState.Keyboard); e.Handled = true; } };
        Root.KeyboardAccelerators.Add(find);

        AppServices.CatalogChanged += (_, _) => DispatcherQueue.TryEnqueue(UpdateAccountLine);
        Closed += (_, _) => ExitNow(App.ExitCode);

        if (App.SelfTest != null) return; // the self-test drives the window itself

        var line = AppServices.Store.LoadLine();
        if (line == null) ShowSignIn();
        else _ = OpenLineAsync(line, signedInJustNow: false);
    }

    /// <summary>
    /// Saves what needs saving, releases libVLC, and ends the process.
    ///
    /// Letting WinUI tear the window down after libVLC has been used crashed
    /// the process now and then on the CI runner (0xC0000409 in an unloaded
    /// module: a libVLC or Direct3D thread outliving its DLL). Everything worth
    /// keeping is on disk by this point, so the process ends here instead.
    /// </summary>
    public void ExitNow(int code)
    {
        try { Player.Shutdown(); } catch (Exception e) { Log.Error("exit: player", e); }
        try { AppServices.Downloads?.Dispose(); } catch (Exception e) { Log.Error("exit: downloads", e); }
        try { AppServices.Store.Save(); } catch { }
        Log.Info($"exit {code}");
        Environment.Exit(code);
    }

    private void ResizeToFit()
    {
        var area = DisplayArea.GetFromWindowId(AppWindow.Id, DisplayAreaFallback.Primary).WorkArea;
        var w = Math.Min(1500, (int)(area.Width * 0.9));
        var h = Math.Min(940, (int)(area.Height * 0.9));
        AppWindow.MoveAndResize(new Windows.Graphics.RectInt32(area.X + (area.Width - w) / 2, area.Y + (area.Height - h) / 2, w, h));
        if (AppWindow.Presenter is OverlappedPresenter p) { p.PreferredMinimumWidth = 960; p.PreferredMinimumHeight = 600; }
    }

    // ------------------------------------------------------------- sign-in

    public void ShowSignIn()
    {
        Nav.Visibility = Visibility.Collapsed;
        SearchBox.Visibility = Visibility.Collapsed;
        AccountLine.Text = "";
        SignInFrame.Visibility = Visibility.Visible;
        SignInFrame.Navigate(typeof(SignInPage));
    }

    public void SignedIn(XtreamLine line) => _ = OpenLineAsync(line, signedInJustNow: true);

    private async Task OpenLineAsync(XtreamLine line, bool signedInJustNow)
    {
        if (!signedInJustNow) AppServices.Open(line);
        SignInFrame.Visibility = Visibility.Collapsed;
        SignInFrame.Content = null;
        Nav.Visibility = Visibility.Visible;
        SearchBox.Visibility = Visibility.Visible;

        var cached = await AppServices.Catalog!.LoadCachedAsync();
        Navigate(typeof(HomePage));
        Nav.SelectedItem = Nav.MenuItems[0];

        if (!signedInJustNow)
        {
            // Check the account in the background; a lapsed line still opens on the cached catalogue.
            try
            {
                AppServices.Account = await AppServices.Client.LoginAsync(line);
                UpdateAccountLine();
                if (!AppServices.Account.Authenticated)
                    ShowBanner("Your line was refused", "The server didn't accept the saved username and password. Sign out and sign in again from Settings.", InfoBarSeverity.Error);
                else if (!AppServices.Account.IsActive)
                    ShowBanner("Your line isn't active", $"The server says the account is {AppServices.Account.Status}.", InfoBarSeverity.Warning);
            }
            catch (XtreamException e)
            {
                if (!cached) ShowBanner("Couldn't reach your server", e.Message, InfoBarSeverity.Error);
            }
        }
        UpdateAccountLine();
        _ = CheckForUpdateQuietlyAsync();
        if (!cached || AppServices.Catalog!.IsStale) await RefreshCatalogAsync();
    }

    private async Task CheckForUpdateQuietlyAsync()
    {
        if (!AppServices.Settings.CheckForUpdates) return;
        try
        {
            var mgr = new Velopack.UpdateManager(new Velopack.Sources.GithubSource(SettingsPage.UpdateFeed, null, false));
            if (!mgr.IsInstalled) return;
            var update = await mgr.CheckForUpdatesAsync();
            if (update != null)
                ShowBanner("A new version of EnkTel is ready", $"Version {update.TargetFullRelease.Version} is available. Open Settings and choose Check for updates to install it.", InfoBarSeverity.Informational);
        }
        catch (Exception e) { Log.Error("update check", e); }
    }

    public async Task RefreshCatalogAsync()
    {
        if (AppServices.Catalog == null) return;
        _refresh?.Cancel();
        _refresh = new CancellationTokenSource();
        RefreshBar.Visibility = Visibility.Visible;
        var progress = new Progress<string>(s => RefreshText.Text = $"Updating {s.ToLowerInvariant()}…");
        try
        {
            var errors = await AppServices.Catalog.RefreshAsync(progress, _refresh.Token);
            if (errors.Count > 0) ShowBanner("Some of your line didn't update", string.Join("\n", errors), InfoBarSeverity.Warning);
        }
        catch (OperationCanceledException) { }
        catch (Exception e)
        {
            Log.Error("Refresh", e);
            ShowBanner("Couldn't update the channel list", e.Message, InfoBarSeverity.Error);
        }
        finally { RefreshBar.Visibility = Visibility.Collapsed; }
    }

    public void SignOut()
    {
        Player.Stop();
        _refresh?.Cancel();
        AppServices.SignOut();
        ContentFrame.BackStack.Clear();
        ContentFrame.Content = null;
        ShowSignIn();
    }

    private void UpdateAccountLine()
    {
        var a = AppServices.Account;
        var cat = AppServices.Catalog?.Current;
        var parts = new List<string>();
        if (cat != null && cat.Channels.Count > 0) parts.Add($"{cat.Channels.Count:N0} channels · {cat.Movies.Count:N0} movies · {cat.Series.Count:N0} series");
        if (a != null)
        {
            parts.Add(a.Expires is { } exp ? $"active until {exp.ToLocalTime():d MMM yyyy}" : a.IsActive ? "active" : a.Status.ToLowerInvariant());
            if (a.MaxConnections > 0) parts.Add($"{a.MaxConnections} {(a.MaxConnections == 1 ? "screen" : "screens")}");
        }
        AccountLine.Text = string.Join("  ·  ", parts);
    }

    public void ShowBanner(string title, string message, InfoBarSeverity severity)
    {
        Banner.Title = title;
        Banner.Message = message;
        Banner.Severity = severity;
        Banner.IsOpen = true;
    }

    // ---------------------------------------------------------- navigation

    public void Navigate(Type page, object? parameter = null)
    {
        if (ContentFrame.CurrentSourcePageType == page && parameter == null) return;
        ContentFrame.Navigate(page, parameter);
    }

    private void Nav_ItemInvoked(NavigationView sender, NavigationViewItemInvokedEventArgs args)
    {
        if (args.IsSettingsInvoked) { Navigate(typeof(SettingsPage)); return; }
        var tag = (args.InvokedItemContainer?.Tag as string) ?? "";
        var page = tag switch
        {
            "home" => typeof(HomePage),
            "live" => typeof(LiveTvPage),
            "guide" => typeof(GuidePage),
            "movies" => typeof(MoviesPage),
            "series" => typeof(SeriesPage),
            "sports" => typeof(SportsPage),
            "downloads" => typeof(DownloadsPage),
            _ => null,
        };
        if (page != null) Navigate(page);
    }

    private void Nav_BackRequested(NavigationView sender, NavigationViewBackRequestedEventArgs args)
    {
        if (ContentFrame.CanGoBack) ContentFrame.GoBack();
    }

    private void ContentFrame_Navigated(object sender, NavigationEventArgs e)
    {
        var tag = e.SourcePageType.Name switch
        {
            nameof(HomePage) => "home",
            nameof(LiveTvPage) => "live",
            nameof(GuidePage) => "guide",
            nameof(MoviesPage) or nameof(MovieDetailsPage) => "movies",
            nameof(SeriesPage) or nameof(SeriesDetailsPage) => "series",
            nameof(SportsPage) => "sports",
            nameof(DownloadsPage) => "downloads",
            _ => null,
        };
        if (e.SourcePageType == typeof(SettingsPage)) Nav.SelectedItem = Nav.SettingsItem;
        else Nav.SelectedItem = tag == null ? null : Nav.MenuItems.OfType<NavigationViewItem>().FirstOrDefault(i => (string)i.Tag == tag);
    }

    // -------------------------------------------------------------- search

    private void SearchBox_TextChanged(AutoSuggestBox sender, AutoSuggestBoxTextChangedEventArgs args)
    {
        if (args.Reason != AutoSuggestionBoxTextChangeReason.UserInput) return;
        sender.ItemsSource = sender.Text.Trim().Length < 2 ? null : AppServices.Search.Query(sender.Text, 8);
    }

    private void SearchBox_SuggestionChosen(AutoSuggestBox sender, AutoSuggestBoxSuggestionChosenEventArgs args)
    {
        if (args.SelectedItem is SearchHit hit) { Open(hit); sender.Text = ""; }
    }

    private void SearchBox_QuerySubmitted(AutoSuggestBox sender, AutoSuggestBoxQuerySubmittedEventArgs args)
    {
        if (args.ChosenSuggestion is SearchHit hit) { Open(hit); sender.Text = ""; return; }
        if (!string.IsNullOrWhiteSpace(args.QueryText)) ContentFrame.Navigate(typeof(SearchPage), args.QueryText.Trim());
    }

    public void Open(SearchHit hit)
    {
        switch (hit.Item)
        {
            case LiveChannel ch: Play(Playback.ForChannel(ch)); break;
            case Movie m: ContentFrame.Navigate(typeof(MovieDetailsPage), m); break;
            case SeriesItem s: ContentFrame.Navigate(typeof(SeriesDetailsPage), s); break;
        }
    }

    // -------------------------------------------------------------- player

    public void Play(PlayRequest request)
    {
        if (request.Urls.Count == 0) return;
        if (request.Channel != null && request.Kind == PlayKind.Live) AppServices.User?.MarkChannelWatched(request.Channel.StreamId);
        Player.Visibility = Visibility.Visible;
        Player.Play(request);
    }

    public void PlayerClosed()
    {
        Player.Visibility = Visibility.Collapsed;
        SetFullScreen(false);
        if (ContentFrame.Content is Page p && p is IRefreshable r) r.Refresh();
    }

    public bool IsFullScreen => AppWindow.Presenter.Kind == AppWindowPresenterKind.FullScreen;
    public bool IsCompact => AppWindow.Presenter.Kind == AppWindowPresenterKind.CompactOverlay;

    public void SetFullScreen(bool on)
    {
        if (on && !IsFullScreen) AppWindow.SetPresenter(AppWindowPresenterKind.FullScreen);
        else if (!on && IsFullScreen) AppWindow.SetPresenter(AppWindowPresenterKind.Default);
    }

    /// <summary>Picture-in-picture: a small always-on-top window with just the video.</summary>
    public void SetCompact(bool on)
    {
        if (on && !IsCompact)
        {
            AppWindow.SetPresenter(AppWindowPresenterKind.CompactOverlay);
            AppWindow.Resize(new Windows.Graphics.SizeInt32(480, 270));
        }
        else if (!on && IsCompact)
        {
            AppWindow.SetPresenter(AppWindowPresenterKind.Default);
            ResizeToFit();
        }
    }
}

/// <summary>Pages that show resume points or download state refresh when the player closes.</summary>
public interface IRefreshable { void Refresh(); }
