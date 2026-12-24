using EnkTel.App.Services;
using EnkTel.Core.Library;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;

namespace EnkTel.App.Pages;

public sealed partial class HomePage : Page, IRefreshable
{
    public HomePage()
    {
        InitializeComponent();
        NavigationCacheMode = NavigationCacheMode.Enabled;
    }

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        AppServices.CatalogChanged += OnCatalogChanged;
        Refresh();
    }

    protected override void OnNavigatedFrom(NavigationEventArgs e) => AppServices.CatalogChanged -= OnCatalogChanged;

    private void OnCatalogChanged(object? s, EventArgs e) => DispatcherQueue.TryEnqueue(Refresh);

    public void Refresh()
    {
        var hour = DateTime.Now.Hour;
        Greeting.Text = hour < 5 ? "Good evening" : hour < 12 ? "Good morning" : hour < 18 ? "Good afternoon" : "Good evening";
        var a = AppServices.Account;
        AccountText.Text = a == null ? "" :
            (a.Expires is { } exp ? $"Your line is active until {exp.ToLocalTime():d MMMM yyyy}" : "Your line is active") +
            (a.MaxConnections > 0 ? $" · watch on {a.MaxConnections} {(a.MaxConnections == 1 ? "screen" : "screens")} at once" : "");

        var cat = AppServices.Catalog;
        var user = AppServices.User;
        var hideAdult = AppServices.Settings.HideAdult;
        if (cat == null || user == null) return;
        EmptyState.Visibility = cat.IsEmpty ? Visibility.Visible : Visibility.Collapsed;

        Set(ContinueSection, ContinueRow, user.ContinueWatching(20).Select(Tile.From));
        Set(FavSection, FavRow, user.Data.FavouriteChannels.Select(cat.Channel).Where(c => c != null).Select(c => Tile.From(c!)));
        Set(RecentSection, RecentRow, user.Data.RecentChannels.Select(cat.Channel).Where(c => c != null).Take(20).Select(c => Tile.From(c!)));
        Set(MoviesSection, MoviesRow, cat.RecentlyAddedMovies(200).Where(m => !(hideAdult && m.IsAdult)).Take(30).Select(Tile.From));
        Set(SeriesSection, SeriesRow, cat.RecentlyUpdatedSeries(30).Select(Tile.From));
    }

    private static void Set(FrameworkElement section, ListView row, IEnumerable<Tile> tiles)
    {
        var list = tiles.ToList();
        row.ItemsSource = list;
        section.Visibility = list.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
    }

    private async void Tile_Click(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is not Tile t || App.Main == null) return;
        switch (t.Item)
        {
            case LiveChannel c: App.Main.Play(Playback.ForChannel(c, ((sender as ListView)?.ItemsSource as List<Tile>)?.Select(x => x.Item).OfType<LiveChannel>().ToList())); break;
            case Movie m: Frame.Navigate(typeof(MovieDetailsPage), m); break;
            case SeriesItem s: Frame.Navigate(typeof(SeriesDetailsPage), s); break;
            case WatchProgress p: await ResumeAsync(p); break;
        }
    }

    /// <summary>Continue watching: a film plays straight away; an episode needs its series loaded first.</summary>
    private async Task ResumeAsync(WatchProgress p)
    {
        var cat = AppServices.Catalog;
        if (cat == null || App.Main == null) return;
        var id = long.Parse(p.Key.Split(':')[1]);
        if (p.Key.StartsWith("movie:") && cat.Movie(id) is { } m) { App.Main.Play(Playback.ForMovie(m, resume: true)); return; }
        if (p.SeriesId > 0 && cat.Series(p.SeriesId) is { } s)
        {
            try
            {
                var d = await AppServices.Client.SeriesInfoAsync(AppServices.Line!, s);
                var all = d.Seasons.SelectMany(x => x.Episodes).ToList();
                var i = all.FindIndex(x => x.Id == id);
                if (i >= 0) { App.Main.Play(Playback.ForEpisode(d.Series, all, i, resume: true)); return; }
            }
            catch (XtreamException ex) { App.Main.ShowBanner("Couldn't open the series", ex.Message, InfoBarSeverity.Error); return; }
            Frame.Navigate(typeof(SeriesDetailsPage), s);
        }
    }
}
