using EnkTel.App.Services;
using EnkTel.Core.Downloads;
using EnkTel.Core.Library;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Navigation;

namespace EnkTel.App.Pages;

public sealed class EpisodeRow
{
    public Episode Episode { get; init; } = new();
    public string Label => Playback.EpisodeLabel(Episode);
    public string Image { get; init; } = "";
    public string Plot => Episode.Plot;
    public string Meta => string.Join("  ·  ", new[]
    {
        Episode.Duration > TimeSpan.Zero ? $"{(int)Episode.Duration.TotalMinutes} min" : "",
        Episode.AirDate,
        Episode.Rating > 0 ? $"★ {Episode.Rating:0.0}" : "",
    }.Where(s => s.Length > 0));
    public double Progress { get; init; }
    public string DownloadState { get; init; } = "";
}

public sealed partial class SeriesDetailsPage : Page, IRefreshable
{
    private SeriesItem _series = new();
    private SeriesDetails? _details;
    private List<Episode> _all = new();

    public SeriesDetailsPage() => InitializeComponent();

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        if (e.Parameter is not SeriesItem s) return;
        _series = s;
        TitleText.Text = s.Name;
        Poster.Source = Img(s.Cover, 400);
        Plot.Text = s.Plot;
        Facts.Text = Join(s.Year, s.Rating > 0 ? $"★ {s.Rating:0.0}" : "", s.Genre);
        FavButton.IsChecked = AppServices.User?.IsFavouriteSeries(s.SeriesId) == true;
        if (AppServices.Downloads != null) AppServices.Downloads.Changed += OnDownloadChanged;

        Loading.Visibility = Visibility.Visible;
        try
        {
            _details = await AppServices.Client.SeriesInfoAsync(AppServices.Line!, s);
            _series = _details.Series;
            _all = _details.Seasons.SelectMany(x => x.Episodes).ToList();
            Plot.Text = _details.Series.Plot;
            Cast.Text = Join(_details.Director.Length > 0 ? $"Director: {_details.Director}" : "", _details.Cast.Length > 0 ? $"Cast: {_details.Cast}" : "");
            Facts.Text = Join(s.Year, s.Rating > 0 ? $"★ {s.Rating:0.0}" : "", _details.Series.Genre,
                $"{_details.Seasons.Count} {(_details.Seasons.Count == 1 ? "season" : "seasons")}, {_all.Count} episodes");
            TrailerButton.Visibility = _details.TrailerUrl.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
            if (_details.Backdrop.Length > 0) Backdrop.Source = Img(_details.Backdrop, 1280);
            SeasonPicker.ItemsSource = _details.Seasons;
            SeasonPicker.Visibility = _details.Seasons.Count > 0 ? Visibility.Visible : Visibility.Collapsed;
            // Open on the season of the episode to continue, or the first.
            var resume = ResumeIndex();
            var season = resume >= 0 ? _details.Seasons.FirstOrDefault(x => x.Number == _all[resume].Season) : null;
            SeasonPicker.SelectedItem = season ?? _details.Seasons.FirstOrDefault();
            PlayButton.IsEnabled = DownloadSeason.IsEnabled = _all.Count > 0;
            if (_all.Count == 0) Plot.Text = (Plot.Text + "\n\nThis series has no episodes on your line yet.").Trim();
            Refresh();
        }
        catch (XtreamException ex) { Plot.Text = "Couldn't load the episodes: " + ex.Message; }
        finally { Loading.Visibility = Visibility.Collapsed; }
    }

    protected override void OnNavigatedFrom(NavigationEventArgs e)
    {
        if (AppServices.Downloads != null) AppServices.Downloads.Changed -= OnDownloadChanged;
    }

    private void OnDownloadChanged(object? s, DownloadItem? i)
    {
        if (i == null || i.Key.StartsWith("episode:")) DispatcherQueue.TryEnqueue(ShowSeason);
    }

    /// <summary>The episode to continue: the most recent unfinished one, else the one after the last finished.</summary>
    private int ResumeIndex()
    {
        var user = AppServices.User;
        if (user == null || _all.Count == 0) return -1;
        var progress = _all.Select((e, i) => (i, p: user.ProgressFor(UserData.EpisodeKey(e.Id)))).Where(x => x.p != null).OrderByDescending(x => x.p!.UpdatedAt).FirstOrDefault();
        if (progress.p == null) return -1;
        if (!progress.p.Finished) return progress.i;
        return progress.i + 1 < _all.Count ? progress.i + 1 : -1;
    }

    public void Refresh()
    {
        var i = ResumeIndex();
        PlayText.Text = i >= 0 ? $"Continue {Playback.EpisodeLabel(_all[i]).Split(" · ")[0]}" : "Play from episode 1";
        ShowSeason();
    }

    private void Season_Changed(object sender, SelectionChangedEventArgs e) => ShowSeason();

    private void ShowSeason()
    {
        if (SeasonPicker.SelectedItem is not Season s) return;
        var user = AppServices.User;
        var dm = AppServices.Downloads;
        Episodes.ItemsSource = s.Episodes.Select(e =>
        {
            var key = UserData.EpisodeKey(e.Id);
            var p = user?.ProgressFor(key);
            var d = dm?.Find(key);
            return new EpisodeRow
            {
                Episode = e,
                Image = e.Image.Length > 0 ? e.Image : (s.Cover.Length > 0 ? s.Cover : _series.Cover),
                Progress = p == null ? 0 : p.Finished ? 100 : p.Fraction * 100,
                DownloadState = d?.State switch
                {
                    DownloadState.Completed => "Downloaded",
                    DownloadState.Downloading => $"{d.Fraction:P0}",
                    DownloadState.Queued => "Waiting",
                    DownloadState.Paused => "Paused",
                    DownloadState.Failed => "Failed",
                    _ => "",
                },
            };
        }).ToList();
    }

    private void Play_Click(object sender, RoutedEventArgs e)
    {
        if (_all.Count == 0) return;
        var i = ResumeIndex();
        App.Main?.Play(Playback.ForEpisode(_series, _all, i < 0 ? 0 : i, resume: true));
    }

    private void Episode_Click(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is not EpisodeRow r) return;
        var i = _all.FindIndex(x => x.Id == r.Episode.Id);
        if (i >= 0) App.Main?.Play(Playback.ForEpisode(_series, _all, i, resume: true));
    }

    private void EpisodeDownload_Click(object sender, RoutedEventArgs e)
    {
        if ((sender as FrameworkElement)?.DataContext is EpisodeRow r) Enqueue(r.Episode);
        ShowSeason();
    }

    private void DownloadSeason_Click(object sender, RoutedEventArgs e)
    {
        if (SeasonPicker.SelectedItem is Season s) foreach (var ep in s.Episodes) Enqueue(ep);
        ShowSeason();
        App.Main?.ShowBanner("Added to Downloads", $"{(SeasonPicker.SelectedItem as Season)?.Name} will download one episode at a time.", InfoBarSeverity.Success);
    }

    private void Enqueue(Episode ep)
    {
        var dm = AppServices.Downloads;
        if (dm == null || AppServices.Line == null) return;
        var key = UserData.EpisodeKey(ep.Id);
        var existing = dm.Find(key);
        if (existing is { State: DownloadState.Failed or DownloadState.Paused }) { dm.Resume(existing.Id); return; }
        if (existing != null) return;
        var label = Playback.EpisodeLabel(ep);
        var title = label.Contains(_series.Name, StringComparison.OrdinalIgnoreCase) ? label : $"{_series.Name} {label}";
        dm.Enqueue(key, title, ep.Image.Length > 0 ? ep.Image : _series.Cover, StreamUrls.Episode(AppServices.Line, ep), ep.Extension);
    }

    private async void Trailer_Click(object sender, RoutedEventArgs e)
    {
        if (_details?.TrailerUrl is { Length: > 0 } url) await Windows.System.Launcher.LaunchUriAsync(new Uri(url));
    }

    private void Fav_Click(object sender, RoutedEventArgs e)
    {
        if (AppServices.User != null) FavButton.IsChecked = AppServices.User.ToggleFavouriteSeries(_series.SeriesId);
    }

    private static ImageSource? Img(string url, int width) => (ImageSource?)new ImageUrlConverter { Width = width }.Convert(url, typeof(object), null!, "");
    private static string Join(params string[] xs) => string.Join("  ·  ", xs.Where(x => !string.IsNullOrWhiteSpace(x)));
}
