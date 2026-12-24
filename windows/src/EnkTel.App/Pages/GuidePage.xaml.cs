using System.Collections.ObjectModel;
using EnkTel.App.Services;
using EnkTel.Core.Epg;
using EnkTel.Core.Xtream;
using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Navigation;

namespace EnkTel.App.Pages;

/// <summary>A guide cell: one programme, placed by its start time inside the visible window.</summary>
public sealed class GuideCell
{
    public Programme Programme { get; init; } = new();
    public LiveChannel Channel { get; init; } = new();
    public Thickness Margin { get; init; }
    public double Width { get; init; }
    public string Title => Programme.Title.Length > 0 ? Programme.Title : "No information";
    public string Time => $"{Programme.Start.ToLocalTime():HH:mm}–{Programme.End.ToLocalTime():HH:mm}";
    public string Tooltip => Programme.Description.Length > 0 ? $"{Title}\n{Time}\n\n{Programme.Description}" : $"{Title}\n{Time}";
    public Brush Background { get; init; } = new SolidColorBrush(Colors.Transparent);
}

public sealed class GuideRow : Observable
{
    public LiveChannel Channel { get; }
    public GuideRow(LiveChannel c) { Channel = c; }
    public string Name => Channel.Name;
    public string Logo => Channel.Logo;
    public IReadOnlyList<Programme>? Programmes { get; set; }
    public bool Requested { get; set; }
    private ObservableCollection<GuideCell> _cells = new();
    public ObservableCollection<GuideCell> Cells { get => _cells; set => Set(ref _cells, value); }
}

/// <summary>
/// The TV guide: one category at a time, a four-hour window that fits the
/// screen (no sideways scrolling), with the guide for each row fetched only
/// when the row comes into view.
/// </summary>
public sealed partial class GuidePage : Page
{
    private const int WindowMinutes = 240;
    private DateTimeOffset _start;
    private double _pxPerMinute = 4;
    private List<GuideRow> _rows = new();
    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer _clock;

    private static readonly SolidColorBrush NowBrush = new(ColorHelper.FromArgb(255, 0x1A, 0x3A, 0x4D));
    private static readonly SolidColorBrush PastBrush = new(ColorHelper.FromArgb(255, 0x0E, 0x12, 0x17));
    private static readonly SolidColorBrush ArchiveBrush = new(ColorHelper.FromArgb(255, 0x16, 0x1C, 0x26));
    private static readonly SolidColorBrush FutureBrush = new(ColorHelper.FromArgb(255, 0x11, 0x15, 0x1B));

    public GuidePage()
    {
        InitializeComponent();
        NavigationCacheMode = NavigationCacheMode.Enabled;
        _start = RoundDown(DateTimeOffset.Now.AddMinutes(-30));
        _clock = DispatcherQueue.CreateTimer();
        _clock.Interval = TimeSpan.FromMinutes(1);
        _clock.Tick += (_, _) => PlaceNowLine();
    }

    private static DateTimeOffset RoundDown(DateTimeOffset t) => new(t.Year, t.Month, t.Day, t.Hour, t.Minute >= 30 ? 30 : 0, 0, t.Offset);

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        _clock.Start();
        if (CategoryPicker.ItemsSource != null) return;
        var cat = AppServices.Catalog;
        if (cat == null) return;
        var user = AppServices.User!;
        var hideAdult = AppServices.Settings.HideAdult;
        var withChannels = cat.Current.Channels.Where(c => !(hideAdult && c.IsAdult)).SelectMany(c => c.CategoryIds.Count > 0 ? c.CategoryIds : new[] { c.CategoryId }).ToHashSet();
        var items = new List<CategoryRow>();
        if (user.Data.FavouriteChannels.Count > 0) items.Add(new CategoryRow(CategoryRow.Favourites, "★ Favourites", 0));
        items.AddRange(cat.Current.LiveCategories.Where(c => withChannels.Contains(c.Id)).Select(c => new CategoryRow(c.Id, c.Name, 0)));
        CategoryPicker.ItemsSource = items;
        if (items.Count > 0) CategoryPicker.SelectedIndex = 0;
    }

    protected override void OnNavigatedFrom(NavigationEventArgs e) => _clock.Stop();

    private void Category_Changed(object sender, SelectionChangedEventArgs e)
    {
        if (CategoryPicker.SelectedItem is not CategoryRow c || AppServices.Catalog is not { } cat) return;
        var hideAdult = AppServices.Settings.HideAdult;
        var channels = c.Id == CategoryRow.Favourites
            ? AppServices.User!.Data.FavouriteChannels.Select(cat.Channel).Where(x => x != null).Select(x => x!)
            : cat.ChannelsIn(c.Id);
        _rows = channels.Where(x => !(hideAdult && x.IsAdult)).Select(x => new GuideRow(x)).ToList();
        Rows.ItemsSource = _rows;
    }

    private void Rows_ContainerContentChanging(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.InRecycleQueue || args.Item is not GuideRow row) return;
        if (row.Programmes != null) { Layout(row); return; }
        if (row.Requested || AppServices.Line is not { } line) return;
        row.Requested = true;
        _ = Task.Run(async () =>
        {
            // Full table where the channel keeps an archive, so past cells can offer catch-up.
            List<Programme> p;
            try { p = row.Channel.HasArchive ? await AppServices.Guide.FullAsync(line, row.Channel.StreamId) : await AppServices.Guide.UpcomingAsync(line, row.Channel.StreamId); }
            catch { p = new List<Programme>(); }
            DispatcherQueue.TryEnqueue(() => { row.Programmes = p; Layout(row); });
        });
    }

    private void Layout(GuideRow row)
    {
        var end = _start.AddMinutes(WindowMinutes);
        var now = DateTimeOffset.Now;
        var cells = new ObservableCollection<GuideCell>();
        foreach (var p in row.Programmes ?? Array.Empty<Programme>())
        {
            if (p.End <= _start || p.Start >= end) continue;
            var from = p.Start < _start ? _start : p.Start;
            var to = p.End > end ? end : p.End;
            var left = (from - _start).TotalMinutes * _pxPerMinute;
            var width = Math.Max(4, (to - from).TotalMinutes * _pxPerMinute - 3);
            var bg = p.IsOn(now) ? NowBrush
                : p.End <= now ? (StreamUrls.CatchupAvailable(row.Channel, p.Start, now) ? ArchiveBrush : PastBrush)
                : FutureBrush;
            cells.Add(new GuideCell { Programme = p, Channel = row.Channel, Margin = new Thickness(left, 0, 0, 0), Width = width, Background = bg });
        }
        row.Cells = cells;
    }

    private void Ruler_SizeChanged(object sender, SizeChangedEventArgs e)
    {
        _pxPerMinute = Math.Max(1.5, e.NewSize.Width / WindowMinutes);
        DrawRuler();
        foreach (var r in _rows.Where(r => r.Programmes != null)) Layout(r);
    }

    private void DrawRuler()
    {
        Ruler.Children.Clear();
        for (var m = 0; m < WindowMinutes; m += 30)
        {
            Ruler.Children.Add(new TextBlock
            {
                Text = _start.AddMinutes(m).ToString("HH:mm"),
                Margin = new Thickness(m * _pxPerMinute, 0, 0, 0),
                HorizontalAlignment = HorizontalAlignment.Left,
                Style = (Style)Application.Current.Resources["Faint"],
            });
        }
        DayText.Text = _start.Date == DateTimeOffset.Now.Date ? "Today" : _start.ToString("dddd d MMM");
        PlaceNowLine();
    }

    private void PlaceNowLine()
    {
        var mins = (DateTimeOffset.Now - _start).TotalMinutes;
        NowLine.Visibility = mins >= 0 && mins <= WindowMinutes ? Visibility.Visible : Visibility.Collapsed;
        NowLine.Margin = new Thickness(Math.Max(0, mins) * _pxPerMinute, 0, 0, 0);
    }

    private void Shift(TimeSpan by)
    {
        _start = _start.Add(by);
        DrawRuler();
        foreach (var r in _rows.Where(r => r.Programmes != null)) Layout(r);
    }

    private void Earlier_Click(object sender, RoutedEventArgs e) => Shift(TimeSpan.FromHours(-2));
    private void Later_Click(object sender, RoutedEventArgs e) => Shift(TimeSpan.FromHours(2));
    private void Now_Click(object sender, RoutedEventArgs e) => Shift(RoundDown(DateTimeOffset.Now.AddMinutes(-30)) - _start);

    private void Channel_Click(object sender, RoutedEventArgs e)
    {
        if ((sender as FrameworkElement)?.DataContext is GuideRow r) App.Main?.Play(Playback.ForChannel(r.Channel, _rows.Select(x => x.Channel).ToList()));
    }

    private void Cell_Click(object sender, RoutedEventArgs e)
    {
        if ((sender as FrameworkElement)?.DataContext is not GuideCell c || App.Main == null) return;
        var now = DateTimeOffset.Now;
        if (c.Programme.IsOn(now)) App.Main.Play(Playback.ForChannel(c.Channel, _rows.Select(x => x.Channel).ToList()));
        else if (c.Programme.End <= now && StreamUrls.CatchupAvailable(c.Channel, c.Programme.Start, now)) App.Main.Play(Playback.ForCatchup(c.Channel, c.Programme));
        else
        {
            var tip = new TeachingTip
            {
                Target = sender as FrameworkElement,
                Title = c.Title,
                Subtitle = $"{c.Channel.Name} · {c.Programme.Start.ToLocalTime():dddd HH:mm}–{c.Programme.End.ToLocalTime():HH:mm}",
                Content = new TextBlock { Text = c.Programme.Description.Length > 0 ? c.Programme.Description : (c.Programme.End <= now ? "This channel doesn't keep this programme for catch-up." : "Not on yet."), TextWrapping = TextWrapping.Wrap },
                IsLightDismissEnabled = true,
            };
            ((Grid)Content).Children.Add(tip);
            tip.Closed += (_, _) => ((Grid)Content).Children.Remove(tip);
            tip.IsOpen = true;
        }
    }
}
