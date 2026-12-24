using EnkTel.App.Services;
using EnkTel.Core.Downloads;
using EnkTel.Core.Library;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Navigation;

namespace EnkTel.App.Pages;

public sealed partial class MovieDetailsPage : Page, IRefreshable
{
    private Movie _movie = new();
    private MovieDetails? _details;

    public MovieDetailsPage() => InitializeComponent();

    protected override async void OnNavigatedTo(NavigationEventArgs e)
    {
        if (e.Parameter is not Movie m) return;
        _movie = m;
        TitleText.Text = m.Name;
        Poster.Source = Img(m.Poster, 520);
        Facts.Text = Join(m.Year, m.Rating > 0 ? $"★ {m.Rating:0.0}" : "", AppServices.Catalog?.CategoryName(MediaKind.Movie, m.CategoryId) ?? "");
        FavButton.IsChecked = AppServices.User?.IsFavouriteMovie(m.StreamId) == true;
        Refresh();
        if (AppServices.Downloads != null) AppServices.Downloads.Changed += OnDownloadChanged;

        Loading.Visibility = Visibility.Visible;
        try
        {
            _details = await AppServices.Client.MovieInfoAsync(AppServices.Line!, m);
            _movie = _details.Movie;
            Plot.Text = _details.Plot;
            Cast.Text = Join(_details.Director.Length > 0 ? $"Director: {_details.Director}" : "", _details.Cast.Length > 0 ? $"Cast: {_details.Cast}" : "");
            Facts.Text = Join(m.Year.Length > 0 ? m.Year : _details.ReleaseDate, _details.Duration > TimeSpan.Zero ? $"{(int)_details.Duration.TotalHours}h {_details.Duration.Minutes:00}m" : "",
                m.Rating > 0 ? $"★ {m.Rating:0.0}" : "", _details.Genre, _details.Country);
            TechText.Text = Join(_details.VideoInfo, _details.AudioInfo, _movie.Extension.ToUpperInvariant());
            TrailerButton.Visibility = _details.TrailerUrl.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
            if (_details.Backdrop.Length > 0) Backdrop.Source = Img(_details.Backdrop, 1280);
            if (m.Poster.Length == 0) Poster.Source = Img(_details.Movie.Poster, 520);
        }
        catch (XtreamException ex) { Plot.Text = "Couldn't load the details: " + ex.Message; }
        finally { Loading.Visibility = Visibility.Collapsed; }
    }

    protected override void OnNavigatedFrom(NavigationEventArgs e)
    {
        if (AppServices.Downloads != null) AppServices.Downloads.Changed -= OnDownloadChanged;
    }

    private void OnDownloadChanged(object? s, DownloadItem? i)
    {
        if (i == null || i.Key == UserData.MovieKey(_movie.StreamId)) DispatcherQueue.TryEnqueue(Refresh);
    }

    public void Refresh()
    {
        var p = AppServices.User?.ProgressFor(UserData.MovieKey(_movie.StreamId));
        var resumable = p is { Finished: false } && p.PositionMs > 60_000;
        PlayText.Text = resumable ? $"Resume from {TimeSpan.FromMilliseconds(p!.PositionMs):h\\:mm\\:ss}" : "Play";
        RestartButton.Visibility = resumable ? Visibility.Visible : Visibility.Collapsed;

        var d = AppServices.Downloads?.Find(UserData.MovieKey(_movie.StreamId));
        DownloadText.Text = d?.State switch
        {
            DownloadState.Completed => "Downloaded",
            DownloadState.Downloading => $"Downloading {d.Fraction:P0}",
            DownloadState.Queued => AppServices.Downloads!.IsHeld ? "Waiting until you stop watching" : "Waiting to download",
            DownloadState.Paused => "Download paused",
            DownloadState.Failed => "Download failed. Try again",
            _ => "Download",
        };
    }

    private void Play_Click(object sender, RoutedEventArgs e) => App.Main?.Play(Playback.ForMovie(_movie, resume: true));
    private void Restart_Click(object sender, RoutedEventArgs e) => App.Main?.Play(Playback.ForMovie(_movie, resume: false));

    private void Download_Click(object sender, RoutedEventArgs e)
    {
        var dm = AppServices.Downloads;
        if (dm == null || AppServices.Line == null) return;
        var key = UserData.MovieKey(_movie.StreamId);
        var existing = dm.Find(key);
        if (existing is { State: DownloadState.Completed }) { Frame.Navigate(typeof(DownloadsPage)); return; }
        if (existing is { State: DownloadState.Failed or DownloadState.Paused }) { dm.Resume(existing.Id); return; }
        if (existing != null) { Frame.Navigate(typeof(DownloadsPage)); return; }
        dm.Enqueue(key, _movie.Year.Length > 0 && !_movie.Name.Contains(_movie.Year) ? $"{_movie.Name} ({_movie.Year})" : _movie.Name,
            _movie.Poster, StreamUrls.Movie(AppServices.Line, _movie), _movie.Extension);
        Refresh();
    }

    private async void Trailer_Click(object sender, RoutedEventArgs e)
    {
        if (_details?.TrailerUrl is { Length: > 0 } url) await Windows.System.Launcher.LaunchUriAsync(new Uri(url));
    }

    private void Fav_Click(object sender, RoutedEventArgs e)
    {
        if (AppServices.User != null) FavButton.IsChecked = AppServices.User.ToggleFavouriteMovie(_movie.StreamId);
    }

    private static ImageSource? Img(string url, int width) => (ImageSource?)new ImageUrlConverter { Width = width }.Convert(url, typeof(object), null!, "");
    private static string Join(params string[] xs) => string.Join("  ·  ", xs.Where(x => !string.IsNullOrWhiteSpace(x)));
}
