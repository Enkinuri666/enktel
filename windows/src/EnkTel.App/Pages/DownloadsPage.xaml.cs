using EnkTel.App.Services;
using EnkTel.Core.Downloads;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;

namespace EnkTel.App.Pages;

public sealed class DownloadRow : Observable
{
    public DownloadItem Item { get; init; } = new();
    /// <summary>Re-read the item; the list updates in place so buttons don't jump under the mouse.</summary>
    public void Update(bool held)
    {
        Held = held;
        foreach (var n in new[] { nameof(Percent), nameof(ShowProgress), nameof(CanPlay), nameof(CanPause), nameof(CanResume), nameof(Status) }) Raise(n);
    }
    public string Title => Item.Title;
    public string Image => Item.Image;
    public double Percent => Item.Fraction * 100;
    public Visibility ShowProgress => Item.State is DownloadState.Downloading or DownloadState.Paused or DownloadState.Queued && Item.ReceivedBytes > 0 ? Visibility.Visible : Visibility.Collapsed;
    public Visibility CanPlay => Item.State == DownloadState.Completed ? Visibility.Visible : Visibility.Collapsed;
    public Visibility CanPause => Item.State is DownloadState.Downloading or DownloadState.Queued ? Visibility.Visible : Visibility.Collapsed;
    public Visibility CanResume => Item.State is DownloadState.Paused or DownloadState.Failed ? Visibility.Visible : Visibility.Collapsed;
    public bool Held { get; set; }

    public string Status => Item.State switch
    {
        DownloadState.Completed => $"Downloaded · {Size(Item.TotalBytes > 0 ? Item.TotalBytes : Item.ReceivedBytes)} · {Item.FilePath}",
        DownloadState.Downloading => $"{Size(Item.ReceivedBytes)} of {(Item.TotalBytes > 0 ? Size(Item.TotalBytes) : "?")}" + (Item.Speed > 0 ? $" · {Size((long)Item.Speed)}/s" + Eta() : ""),
        DownloadState.Queued => Held ? "Waiting until you stop watching" : "Waiting",
        DownloadState.Paused => $"Paused at {Size(Item.ReceivedBytes)}",
        DownloadState.Failed => Item.Error.Length > 0 ? Item.Error : "Failed",
        _ => "",
    };

    private string Eta()
    {
        if (Item.TotalBytes <= 0 || Item.Speed <= 0) return "";
        var left = TimeSpan.FromSeconds((Item.TotalBytes - Item.ReceivedBytes) / Item.Speed);
        return left.TotalHours >= 1 ? $" · {(int)left.TotalHours} h {left.Minutes} min left" : $" · {Math.Max(1, left.Minutes)} min left";
    }

    private static string Size(long b) => b >= 1L << 30 ? $"{b / (double)(1L << 30):0.0} GB" : b >= 1L << 20 ? $"{b / (double)(1L << 20):0} MB" : $"{b / 1024.0:0} KB";
}

public sealed partial class DownloadsPage : Page
{
    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer _timer;

    public DownloadsPage()
    {
        InitializeComponent();
        _timer = DispatcherQueue.CreateTimer();
        _timer.Interval = TimeSpan.FromSeconds(1);
        _timer.Tick += (_, _) => Show();
    }

    protected override void OnNavigatedTo(NavigationEventArgs e) { Show(); _timer.Start(); }
    protected override void OnNavigatedFrom(NavigationEventArgs e) => _timer.Stop();

    private void Show()
    {
        var dm = AppServices.Downloads;
        if (dm == null) return;
        var held = dm.IsHeld;
        var items = dm.Items.Where(i => i.State != DownloadState.Cancelled).OrderBy(i => i.State == DownloadState.Completed).ThenBy(i => i.AddedAt).ToList();
        var current = Items.ItemsSource as List<DownloadRow>;
        if (current != null && current.Select(r => r.Item.Id).SequenceEqual(items.Select(i => i.Id)))
            foreach (var r in current) r.Update(held);
        else
            Items.ItemsSource = items.Select(i => new DownloadRow { Item = i, Held = held }).ToList();
        Note.Text = items.Count == 0
            ? "Nothing downloaded yet. Open a movie or a series and choose Download to watch it later without a connection."
            : $"Saved to {AppServices.Settings.DownloadFolder}. One file downloads at a time{(AppServices.Settings.PauseDownloadsWhilePlaying ? ", and downloads pause while you watch so your line isn't used twice" : "")}.";
    }

    private static DownloadItem? ItemOf(object sender) => ((sender as FrameworkElement)?.DataContext as DownloadRow)?.Item;

    private void Play_Click(object sender, RoutedEventArgs e)
    {
        if (ItemOf(sender) is { } i && File.Exists(i.FilePath)) App.Main?.Play(Playback.ForFile(i.FilePath, i.Title));
    }

    private void Pause_Click(object sender, RoutedEventArgs e) { if (ItemOf(sender) is { } i) AppServices.Downloads?.Pause(i.Id); Show(); }
    private void Resume_Click(object sender, RoutedEventArgs e) { if (ItemOf(sender) is { } i) AppServices.Downloads?.Resume(i.Id); Show(); }

    private async void Remove_Click(object sender, RoutedEventArgs e)
    {
        if (ItemOf(sender) is not { } i || AppServices.Downloads is not { } dm) return;
        if (i.State == DownloadState.Completed)
        {
            var dialog = new ContentDialog
            {
                XamlRoot = XamlRoot,
                Title = "Remove this download?",
                Content = $"“{i.Title}” will be deleted from this PC.",
                PrimaryButtonText = "Delete file",
                CloseButtonText = "Keep",
                DefaultButton = ContentDialogButton.Close,
            };
            if (await dialog.ShowAsync() != ContentDialogResult.Primary) return;
            dm.Remove(i.Id, deleteFile: true);
        }
        else dm.Remove(i.Id, deleteFile: false);
        Show();
    }

    private async void OpenFolder_Click(object sender, RoutedEventArgs e)
    {
        var folder = AppServices.Settings.DownloadFolder;
        Directory.CreateDirectory(folder);
        await Windows.System.Launcher.LaunchFolderPathAsync(folder);
    }
}
