using EnkTel.App.Services;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;

namespace EnkTel.App.Pages;

public sealed partial class MoviesPage : Page, IRefreshable
{
    private string? _category;

    public MoviesPage()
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
    public void Refresh() => Show();

    private IEnumerable<Movie> Visible => AppServices.Catalog!.Current.Movies.Where(m => !(AppServices.Settings.HideAdult && m.IsAdult));

    private void LoadCategories()
    {
        var cat = AppServices.Catalog;
        if (cat == null) return;
        var counts = Visible.GroupBy(m => m.CategoryId).ToDictionary(g => g.Key, g => g.Count());
        var rows = new List<CategoryRow>
        {
            new(CategoryRow.All, "All movies", counts.Values.Sum()),
            new(CategoryRow.Favourites, "★ Favourites", AppServices.User!.Data.FavouriteMovies.Count),
        };
        rows.AddRange(cat.Current.MovieCategories.Where(c => counts.ContainsKey(c.Id)).Select(c => new CategoryRow(c.Id, c.Name, counts[c.Id])));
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
        if (AppServices.Catalog == null || _category == null || Posters == null) return;
        var user = AppServices.User!;
        var items = _category switch
        {
            CategoryRow.All => Visible,
            CategoryRow.Favourites => Visible.Where(m => user.IsFavouriteMovie(m.StreamId)),
            _ => Visible.Where(m => m.CategoryId == _category),
        };
        var tiles = Library.FilterAndSort(items.Select(m => (Tile.From(m), m.Added, m.Rating, m.Year)), Filter.Text, Sort.SelectedIndex);
        Posters.ItemsSource = tiles;
        CountText.Text = Library.Count(tiles.Count, "movie");
    }

    private void Grid_ItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is Tile { Item: Movie m }) Frame.Navigate(typeof(MovieDetailsPage), m);
    }
}
