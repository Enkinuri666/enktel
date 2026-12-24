using System.ComponentModel;
using System.Runtime.CompilerServices;
using EnkTel.Core.Epg;
using EnkTel.Core.Xtream;
using Microsoft.UI.Xaml;

namespace EnkTel.App.Services;

public abstract class Observable : INotifyPropertyChanged
{
    public event PropertyChangedEventHandler? PropertyChanged;
    protected void Set<T>(ref T field, T value, [CallerMemberName] string? name = null)
    {
        if (EqualityComparer<T>.Default.Equals(field, value)) return;
        field = value;
        PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
    }
    protected void Raise(string name) => PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(name));
}

/// <summary>A channel in a list, with its programme filled in once the row is on screen.</summary>
public sealed class ChannelRow : Observable
{
    public LiveChannel Channel { get; }
    public ChannelRow(LiveChannel c) { Channel = c; }
    public string Name => Channel.Name;
    public string Logo => Channel.Logo;
    public string Number => Channel.Number > 0 ? Channel.Number.ToString() : "";
    public Visibility ArchiveVisible => Channel.HasArchive ? Visibility.Visible : Visibility.Collapsed;

    private string _now = "";
    public string Now { get => _now; set => Set(ref _now, value); }
    private double _progress;
    public double Progress { get => _progress; set => Set(ref _progress, value); }
    private bool _fav;
    public bool IsFavourite { get => _fav; set { Set(ref _fav, value); Raise(nameof(FavVisible)); } }
    public Visibility FavVisible => _fav ? Visibility.Visible : Visibility.Collapsed;

    public bool GuideRequested { get; set; }

    public void Apply(IReadOnlyList<Programme> rows)
    {
        var (now, _) = GuideService.NowNext(rows, DateTimeOffset.UtcNow);
        Now = now?.Title ?? "";
        Progress = now == null ? 0 : now.Progress(DateTimeOffset.UtcNow) * 100;
    }
}

/// <summary>A programme in the channel schedule, with what can be done with it now.</summary>
public sealed class ProgrammeRow
{
    public Programme Programme { get; }
    public LiveChannel Channel { get; }
    public ProgrammeRow(Programme p, LiveChannel c) { Programme = p; Channel = c; }
    public string Time => $"{Programme.Start.ToLocalTime():ddd HH:mm}";
    public string Title => Programme.Title.Length > 0 ? Programme.Title : "No information";
    public string Description => Programme.Description;
    public bool IsNow => Programme.IsOn(DateTimeOffset.UtcNow);
    public bool CanCatchUp => Programme.End <= DateTimeOffset.UtcNow && StreamUrls.CatchupAvailable(Channel, Programme.Start, DateTimeOffset.UtcNow);
    public string Action => IsNow ? "Watch live" : CanCatchUp ? "Watch" : "";
    public Visibility ActionVisible => Action.Length > 0 ? Visibility.Visible : Visibility.Collapsed;
    public Visibility NowVisible => IsNow ? Visibility.Visible : Visibility.Collapsed;
    public double Opacity => Programme.End <= DateTimeOffset.UtcNow && !CanCatchUp ? 0.55 : 1;
}

/// <summary>A category entry, including the made-up ones at the top of a list.</summary>
public sealed record CategoryRow(string Id, string Name, int Count)
{
    public const string All = "__all";
    public const string Favourites = "__fav";
    public const string Recent = "__recent";
    public string CountText => Count > 0 ? Count.ToString("N0") : "";
}
