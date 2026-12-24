using EnkTel.App.Services;
using EnkTel.Core.Search;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Navigation;

namespace EnkTel.App.Pages;

public sealed partial class SearchPage : Page
{
    private string _query = "";

    public SearchPage() => InitializeComponent();

    protected override void OnNavigatedTo(NavigationEventArgs e)
    {
        _query = e.Parameter as string ?? "";
        Show();
    }

    private void Kinds_SelectionChanged(SelectorBar sender, SelectorBarSelectionChangedEventArgs args) => Show();

    private void Show()
    {
        if (Results == null) return;
        MediaKind? only = Kinds.SelectedItem == LiveTab ? MediaKind.Live : Kinds.SelectedItem == MovieTab ? MediaKind.Movie : Kinds.SelectedItem == SeriesTab ? MediaKind.Series : null;
        var hits = AppServices.Search.Query(_query, 300, only);
        Results.ItemsSource = hits;
        Heading.Text = hits.Count == 0 ? $"Nothing found for “{_query}”" : $"Results for “{_query}”";
    }

    private void Results_ItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is SearchHit h) App.Main?.Open(h);
    }
}
