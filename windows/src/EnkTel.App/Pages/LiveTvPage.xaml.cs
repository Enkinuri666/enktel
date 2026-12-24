using EnkTel.App.Services;
using EnkTel.Core.Util;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Navigation;

namespace EnkTel.App.Pages;

public sealed partial class LiveTvPage : Page
{
    private List<ChannelRow> _rows = new();
    private ChannelRow? _selected;
    private CancellationTokenSource? _scheduleCts;
    private string? _lastCategory;

    public LiveTvPage()
    {
        InitializeComponent();
        NavigationCacheMode = NavigationCacheMode.Enabled;
    }

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        AppServices.CatalogChanged += OnCatalogChanged;
        if (Categories.ItemsSource == null) LoadCategories();
    }

    protected override void OnNavigatedFrom(NavigationEventArgs e) => AppServices.CatalogChanged -= OnCatalogChanged;

    private void OnCatalogChanged(object? s, EventArgs e) => DispatcherQueue.TryEnqueue(LoadCategories);

    private void LoadCategories()
    {
        var cat = AppServices.Catalog;
        var user = AppServices.User;
        if (cat == null || user == null) return;
        var hideAdult = AppServices.Settings.HideAdult;
        var visible = cat.Current.Channels.Where(c => !(hideAdult && c.IsAdult)).ToList();
        var counts = visible.SelectMany(c => c.CategoryIds.Count > 0 ? c.CategoryIds : new[] { c.CategoryId }).GroupBy(x => x).ToDictionary(g => g.Key, g => g.Count());
        var rows = new List<CategoryRow>
        {
            new(CategoryRow.Favourites, "★ Favourites", user.Data.FavouriteChannels.Count),
            new(CategoryRow.Recent, "Recently watched", user.Data.RecentChannels.Count),
            new(CategoryRow.All, "All channels", visible.Count),
        };
        rows.AddRange(cat.Current.LiveCategories.Where(c => counts.ContainsKey(c.Id)).Select(c => new CategoryRow(c.Id, c.Name, counts[c.Id])));
        Categories.ItemsSource = rows;
        var keep = rows.FirstOrDefault(r => r.Id == _lastCategory) ?? rows.FirstOrDefault(r => r.Id == CategoryRow.Favourites && r.Count > 0) ?? rows[2];
        Categories.SelectedItem = keep;
    }

    private void Categories_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (Categories.SelectedItem is not CategoryRow c) return;
        _lastCategory = c.Id;
        ShowChannels(c.Id);
    }

    private void ShowChannels(string categoryId)
    {
        var cat = AppServices.Catalog!;
        var user = AppServices.User!;
        var hideAdult = AppServices.Settings.HideAdult;
        IEnumerable<LiveChannel> list = categoryId switch
        {
            CategoryRow.Favourites => user.Data.FavouriteChannels.Select(cat.Channel).Where(c => c != null)!,
            CategoryRow.Recent => user.Data.RecentChannels.Select(cat.Channel).Where(c => c != null)!,
            CategoryRow.All => cat.Current.Channels,
            _ => cat.ChannelsIn(categoryId),
        };
        _rows = list.Where(c => !(hideAdult && c.IsAdult)).Select(c => new ChannelRow(c) { IsFavourite = user.IsFavouriteChannel(c.StreamId) }).ToList();
        ApplyFilter();
    }

    private void Filter_TextChanged(object sender, TextChangedEventArgs e) => ApplyFilter();

    private void ApplyFilter()
    {
        var tokens = TextFold.Tokens(Filter.Text);
        Channels.ItemsSource = tokens.Length == 0 ? _rows : _rows.Where(r => { var f = TextFold.Fold(r.Name); return tokens.All(f.Contains); }).ToList();
    }

    /// <summary>Fill in "what's on" only for rows that actually come on screen.</summary>
    private void Channels_ContainerContentChanging(ListViewBase sender, ContainerContentChangingEventArgs args)
    {
        if (args.InRecycleQueue || args.Item is not ChannelRow row || row.GuideRequested || AppServices.Line == null) return;
        row.GuideRequested = true;
        var line = AppServices.Line;
        _ = Task.Run(async () =>
        {
            var rows = await AppServices.Guide.UpcomingAsync(line, row.Channel.StreamId);
            DispatcherQueue.TryEnqueue(() => row.Apply(rows));
        });
    }

    private void Channels_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (Channels.SelectedItem is not ChannelRow row) return;
        _selected = row;
        DetailName.Text = row.Name;
        DetailLogo.Source = (Microsoft.UI.Xaml.Media.ImageSource?)new ImageUrlConverter { Width = 144 }.Convert(row.Logo, typeof(object), null!, "");
        PlayButton.IsEnabled = FavButton.IsEnabled = true;
        FavButton.IsChecked = row.IsFavourite;
        _ = LoadScheduleAsync(row);
    }

    private async Task LoadScheduleAsync(ChannelRow row)
    {
        _scheduleCts?.Cancel();
        _scheduleCts = new CancellationTokenSource();
        var ct = _scheduleCts.Token;
        Schedule.ItemsSource = null;
        ScheduleTitle.Text = row.Channel.HasArchive ? $"Schedule · catch-up for {Math.Max(1, row.Channel.ArchiveDays)} days" : "Schedule";
        try
        {
            var line = AppServices.Line!;
            var rows = row.Channel.HasArchive
                ? await AppServices.Guide.FullAsync(line, row.Channel.StreamId, ct)
                : await AppServices.Guide.UpcomingAsync(line, row.Channel.StreamId, ct);
            if (ct.IsCancellationRequested) return;
            var now = DateTimeOffset.UtcNow;
            // Archive first (most recent at the bottom, next to now), then now and what's coming.
            var shown = rows.Where(p => p.End > now.AddDays(-Math.Max(1, row.Channel.ArchiveDays))).ToList();
            var items = shown.Select(p => new ProgrammeRow(p, row.Channel)).ToList();
            Schedule.ItemsSource = items;
            var current = items.FirstOrDefault(i => i.IsNow);
            if (current != null) Schedule.ScrollIntoView(current, ScrollIntoViewAlignment.Leading);
            if (items.Count == 0) ScheduleTitle.Text = "No schedule for this channel";
        }
        catch (OperationCanceledException) { }
        catch (Exception ex) { ScheduleTitle.Text = "Couldn't load the schedule"; Log.Error("schedule", ex); }
    }

    private void Play_Click(object sender, RoutedEventArgs e) => PlaySelected();

    private void PlaySelected()
    {
        if (_selected == null) return;
        App.Main?.Play(Playback.ForChannel(_selected.Channel, (Channels.ItemsSource as IEnumerable<ChannelRow>)?.Select(r => r.Channel).ToList()));
    }

    private void Channels_DoubleTapped(object sender, DoubleTappedRoutedEventArgs e) => PlaySelected();

    private void Channels_KeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.Key == Windows.System.VirtualKey.Enter) { PlaySelected(); e.Handled = true; }
    }

    private void Fav_Click(object sender, RoutedEventArgs e)
    {
        if (_selected == null || AppServices.User == null) return;
        _selected.IsFavourite = AppServices.User.ToggleFavouriteChannel(_selected.Channel.StreamId);
        FavButton.IsChecked = _selected.IsFavourite;
    }

    private void ProgrammeAction_Click(object sender, RoutedEventArgs e)
    {
        if ((sender as FrameworkElement)?.DataContext is not ProgrammeRow p || App.Main == null) return;
        if (p.IsNow) App.Main.Play(Playback.ForChannel(p.Channel));
        else if (p.CanCatchUp) App.Main.Play(Playback.ForCatchup(p.Channel, p.Programme));
    }
}
