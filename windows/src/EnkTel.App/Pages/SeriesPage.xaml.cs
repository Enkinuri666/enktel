using EnkTel.App.Services;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;

namespace EnkTel.App.Pages;

public sealed partial class SeriesPage : Page
{
    private string? _category;

    public SeriesPage()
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
        if (cat == null) return;
        var counts = cat.Current.Series.GroupBy(s => s.CategoryId).ToDictionary(g => g.Key, g => g.Count());
        var rows = new List<CategoryRow>
        {
            new(CategoryRow.All, "All series", cat.Current.Series.Count),
            new(CategoryRow.Favourites, "★ Favourites", AppServices.User!.Data.FavouriteSeries.Count),
        };
        rows.AddRange(cat.Current.SeriesCategories.Where(c => counts.ContainsKey(c.Id)).Select(c => new CategoryRow(c.Id, c.Name, counts[c.Id])));
        Categories.ItemsSource = rows;
        Categories.SelectedItem = rows.FirstOrDefault(r => r.Id == _category) ?? rows[0];
    }

    private void Categories_SelectionChanged(object sender, SelectionChangedEventArgs e)
    {
        if (Categories.SelectedItem is CategoryRow c) { _category = c.Id; Show(); }
    }

    private void Filter_TextChanged(object sender, TextChangedEventArgs e) => Show();
    private void Sort_Changed(object sender, SelectionChangedEventArgs e) => Show();

    private void Show()
    {
        if (AppServices.Catalog is not { } cat || _category == null || Posters == null) return;
        var user = AppServices.User!;
        var items = _category switch
        {
            CategoryRow.All => cat.Current.Series,
            CategoryRow.Favourites => cat.Current.Series.Where(s => user.IsFavouriteSeries(s.SeriesId)),
            _ => cat.SeriesIn(_category),
        };
        var tiles = Library.FilterAndSort(items.Select(s => (Tile.From(s), s.LastModified, s.Rating, s.Year)), Filter.Text, Sort.SelectedIndex);
        Posters.ItemsSource = tiles;
        CountText.Text = Library.Count(tiles.Count, "series").Replace("seriess", "series");
    }

    private void Grid_ItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is Tile { Item: SeriesItem s }) Frame.Navigate(typeof(SeriesDetailsPage), s);
    }
}
