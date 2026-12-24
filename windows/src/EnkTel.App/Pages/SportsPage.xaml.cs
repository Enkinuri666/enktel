using EnkTel.App.Services;
using EnkTel.Core.Epg;
using EnkTel.Core.Sports;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Navigation;

namespace EnkTel.App.Pages;

public sealed class EventRow
{
    public SportsEvent Event { get; init; } = null!;
    public string When => Event.IsLive ? "LIVE" : Event.Programme.Start.ToLocalTime().Date == DateTime.Today
        ? Event.Programme.Start.ToLocalTime().ToString("HH:mm")
        : Event.Programme.Start.ToLocalTime().ToString("ddd HH:mm");
    public string SportName => Event.Sport == Sport.Other ? "" : Event.Sport.ToString().Replace('_', ' ');
    public string Logo => Event.Channel.Logo;
    public string Title => Event.Programme.Title;
    public string ChannelName => Event.Channel.Name;
    public double Progress => Event.IsLive ? Event.Programme.Progress(DateTimeOffset.UtcNow) * 100 : 0;
}

/// <summary>
/// Sports hub: every sports channel on the line, what's on them now and the
/// matches coming up, read from the TV guide. The guide for each sports
/// channel is fetched a few at a time and cached, so a revisit is instant.
/// </summary>
public sealed partial class SportsPage : Page
{
    private List<SportsEvent> _live = new();
    private List<SportsEvent> _upcoming = new();
    private Sport? _filter;
    private CancellationTokenSource? _cts;
    private DateTimeOffset _loadedAt;

    public SportsPage()
    {
        InitializeComponent();
        NavigationCacheMode = NavigationCacheMode.Enabled;
    }

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        if (DateTimeOffset.UtcNow - _loadedAt > TimeSpan.FromMinutes(10)) _ = LoadAsync();
    }

    private void Refresh_Click(object sender, RoutedEventArgs e) => _ = LoadAsync();

    private async Task LoadAsync()
    {
        var cat = AppServices.Catalog;
        var line = AppServices.Line;
        if (cat == null || line == null) return;
        _cts?.Cancel();
        _cts = new CancellationTokenSource();
        var ct = _cts.Token;
        var channels = cat.Current.Channels
            .Where(c => !(AppServices.Settings.HideAdult && c.IsAdult))
            .Where(c => SportsHub.IsSportsChannel(c, cat.CategoryName(MediaKind.Live, c.CategoryId)))
            .Take(150)
            .ToList();
        Busy.IsActive = true;
        Status.Text = channels.Count == 0 ? "No sports channels found on your line." : $"Reading the guide for {channels.Count} sports channels…";
        try
        {
            var results = new List<(LiveChannel, IReadOnlyList<Programme>)>();
            var done = 0;
            var tasks = channels.Select(async c =>
            {
                var rows = await AppServices.Guide.UpcomingAsync(line, c.StreamId, ct);
                lock (results) results.Add((c, rows));
                var n = Interlocked.Increment(ref done);
                if (n % 10 == 0) DispatcherQueue.TryEnqueue(() => Status.Text = $"Reading the guide… {n} of {channels.Count}");
            });
            await Task.WhenAll(tasks);
            if (ct.IsCancellationRequested) return;
            (_live, _upcoming) = SportsHub.Build(results, DateTimeOffset.UtcNow, TimeSpan.FromHours(24));
            _loadedAt = DateTimeOffset.UtcNow;
            Status.Text = $"{channels.Count} sports channels · updated {DateTime.Now:HH:mm}";
            BuildChips();
            Show();
        }
        catch (OperationCanceledException) { }
        catch (Exception ex) { Status.Text = "Couldn't read the guide: " + ex.Message; Log.Error("sports", ex); }
        finally { Busy.IsActive = false; }
    }

    private void BuildChips()
    {
        Chips.Children.Clear();
        var present = _live.Concat(_upcoming).Select(e => e.Sport).Where(s => s != Sport.Other).Distinct().OrderBy(s => s).ToList();
        AddChip("All sports", null);
        foreach (var s in present) AddChip(s.ToString().Replace('_', ' '), s);
    }

    private void AddChip(string label, Sport? sport)
    {
        var chip = new ToggleButton { Content = label, IsChecked = _filter == sport, CornerRadius = new CornerRadius(14) };
        chip.Click += (_, _) => { _filter = sport; foreach (var c in Chips.Children.OfType<ToggleButton>()) c.IsChecked = c == chip; Show(); };
        Chips.Children.Add(chip);
    }

    private void Show()
    {
        bool Keep(SportsEvent e) => _filter == null || e.Sport == _filter;
        LiveList.ItemsSource = _live.Where(Keep).Select(e => new EventRow { Event = e }).ToList();
        UpcomingList.ItemsSource = _upcoming.Where(Keep).Select(e => new EventRow { Event = e }).ToList();
    }

    private void Event_Click(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is not EventRow r || App.Main == null) return;
        if (r.Event.IsLive) App.Main.Play(Playback.ForChannel(r.Event.Channel, _live.Select(x => x.Channel).Distinct().ToList()));
        else
        {
            var p = r.Event.Programme;
            App.Main.ShowBanner(p.Title, $"{r.Event.Channel.Name}, {p.Start.ToLocalTime():dddd HH:mm}. It isn't on yet.", InfoBarSeverity.Informational);
        }
    }
}
