using EnkTel.App.Services;
using EnkTel.Core.Library;
using EnkTel.Core.Xtream;
using LibVLCSharp.Platforms.Windows;
using LibVLCSharp.Shared;
using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Windows.Storage.Pickers;
using Windows.System;

namespace EnkTel.App.Controls;

/// <summary>
/// The player: libVLC drawing into a Direct3D 11 swap chain, with EnkTel's
/// controls over it.
///
/// libVLC raises its events on its own threads, and calling back into libVLC
/// from one of those threads can deadlock, so every event is posted to the UI
/// thread before anything is done with it.
/// </summary>
public sealed partial class PlayerView : UserControl
{
    private LibVLC? _vlc;
    private MediaPlayer? _mp;
    private Media? _media;
    private PlayRequest? _req;
    private PlayRequest? _pending;
    private int _urlIndex;
    private int _reconnects;
    private bool _hasPlayed;
    private bool _settingSeek;
    private long _lastProgressSave;
    private int _upNextCountdown;
    private int _ticks;
    private Task? _stopping;
    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer _tick;
    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer _hide;
    private readonly Microsoft.UI.Dispatching.DispatcherQueueTimer _upNext;

    /// <summary>Raised on the UI thread when playback starts (for the self-test).</summary>
    public event EventHandler? PlaybackStarted;
    /// <summary>Raised on the UI thread when every URL failed (for the self-test).</summary>
    public event EventHandler<string>? PlaybackFailed;

    public PlayerView()
    {
        InitializeComponent();
        _tick = DispatcherQueue.CreateTimer();
        _tick.Interval = TimeSpan.FromMilliseconds(500);
        _tick.Tick += (_, _) => OnTick();
        _hide = DispatcherQueue.CreateTimer();
        _hide.Interval = TimeSpan.FromSeconds(3.5);
        _hide.IsRepeating = false;
        _hide.Tick += (_, _) => { if (_mp?.IsPlaying == true && ChannelPanel.Visibility == Visibility.Collapsed && UpNextCard.Visibility == Visibility.Collapsed) Chrome.Opacity = 0; };
        _upNext = DispatcherQueue.CreateTimer();
        _upNext.Interval = TimeSpan.FromSeconds(1);
        _upNext.Tick += (_, _) => UpNextTick();
        VolumeSlider.Value = AppServices.Settings.Volume;
    }

    public MediaPlayer? MediaPlayer => _mp;
    public Media? CurrentMedia => _media;

    // ------------------------------------------------------------ libVLC setup

    private void Video_Initialized(object? sender, InitializedEventArgs e)
    {
        var s = AppServices.Settings;
        var options = new List<string>(e.SwapChainOptions)
        {
            $"--network-caching={Math.Clamp(s.NetworkCachingMs, 300, 20000)}",
            $"--http-user-agent={s.UserAgent}",
            "--http-reconnect",
            "--no-video-title-show",
            "--no-snapshot-preview",
            "--no-osd",
            s.HardwareDecoding ? "--avcodec-hw=d3d11va" : "--avcodec-hw=none",
            s.Deinterlace ? "--deinterlace=-1" : "--deinterlace=0",
            "--deinterlace-mode=yadif",
        };
        if (!string.IsNullOrWhiteSpace(s.PreferredAudioLanguage)) options.Add($"--audio-language={s.PreferredAudioLanguage}");
        if (!string.IsNullOrWhiteSpace(s.PreferredSubtitleLanguage)) options.Add($"--sub-language={s.PreferredSubtitleLanguage}");

        try
        {
            _vlc = new LibVLC(false, options.ToArray());
            _mp = new MediaPlayer(_vlc) { EnableHardwareDecoding = s.HardwareDecoding, Volume = s.Volume };
            Video.MediaPlayer = _mp;
            _mp.Playing += (_, _) => Ui(OnPlaying);
            _mp.Paused += (_, _) => Ui(() => PlayPauseIcon.Glyph = "\uE768");
            _mp.Buffering += (_, a) => Ui(() => OnBuffering(a.Cache));
            _mp.EncounteredError += (_, _) => Ui(OnError);
            _mp.EndReached += (_, _) => Ui(OnEnd);
            _mp.LengthChanged += (_, _) => Ui(UpdateSeekVisibility);
            Log.Info($"libVLC {_vlc.Version} ready");
        }
        catch (Exception ex)
        {
            Log.Error("libVLC init", ex);
            ShowError("The video player couldn't start on this PC. " + ex.Message);
            PlaybackFailed?.Invoke(this, "libVLC init: " + ex.Message);
            return;
        }
        if (_pending != null) { var p = _pending; _pending = null; Play(p); }
    }

    private void Ui(Action a) => DispatcherQueue.TryEnqueue(() => a());

    // ------------------------------------------------------------------- play

    public void Play(PlayRequest req)
    {
        Focus(FocusState.Programmatic);
        if (_mp == null) { _pending = req; ShowBuffering("Starting the player…"); return; }
        SaveProgress(force: true);
        _req = req;
        _urlIndex = 0;
        _reconnects = 0;
        _hasPlayed = false;
        HideUpNext();
        TitleText.Text = req.Title;
        SubtitleText.Text = req.Subtitle;
        LiveBadge.Visibility = req.IsLive ? Visibility.Visible : Visibility.Collapsed;
        Logo.Source = req.IsLive ? (Microsoft.UI.Xaml.Media.ImageSource?)new ImageUrlConverter { Width = 88 }.Convert(req.Image, typeof(object), null!, "") : null;
        var zappable = req.IsLive && (req.ChannelList?.Count > 1 || AppServices.Catalog != null);
        PrevButton.Visibility = NextButton.Visibility = zappable || req.Episodes != null ? Visibility.Visible : Visibility.Collapsed;
        ChannelsButton.Visibility = req.IsLive ? Visibility.Visible : Visibility.Collapsed;
        if (!req.IsLive) ChannelPanel.Visibility = Visibility.Collapsed;
        SeekRow.Visibility = req.CanSeek ? Visibility.Visible : Visibility.Collapsed;
        BackSeekButton.Visibility = ForwardSeekButton.Visibility = req.CanSeek ? Visibility.Visible : Visibility.Collapsed;
        StatsText.Text = "";
        if (AppServices.Settings.PauseDownloadsWhilePlaying && req.Kind != PlayKind.File) AppServices.Downloads?.Hold(true);
        if (req.IsLive) _ = LoadNowPlayingAsync(req);
        ShowChrome();
        StartCurrentUrl();
    }

    private void StartCurrentUrl()
    {
        if (_req == null || _mp == null || _vlc == null) return;
        var url = _req.Urls[_urlIndex];
        ShowBuffering(_reconnects > 0 ? "Reconnecting…" : "Connecting…");
        var old = _media;
        _media = new Media(_vlc, new Uri(url));
        var live = _req.IsLive;
        var caching = Math.Clamp(AppServices.Settings.NetworkCachingMs, 300, 20000);
        _media.AddOption($":network-caching={(live ? caching : Math.Max(caching, 3000))}");
        _media.AddOption($":http-user-agent={AppServices.Settings.UserAgent}");
        if (_req.StartAtMs > 5000 && _urlIndex == 0 && _reconnects == 0) _media.AddOption($":start-time={_req.StartAtMs / 1000.0:0.0}");
        Log.Info($"play {_req.Kind} {url}");
        _mp.Play(_media);
        old?.Dispose();
        _tick.Start();
    }

    private void OnPlaying()
    {
        _hasPlayed = true;
        _reconnects = 0;
        CenterInfo.Visibility = Visibility.Collapsed;
        PlayPauseIcon.Glyph = "\uE769";
        UpdateSeekVisibility();
        ScheduleHide();
        PlaybackStarted?.Invoke(this, EventArgs.Empty);
    }

    private void OnBuffering(float cache)
    {
        if (cache >= 100f) { if (_mp?.IsPlaying == true) CenterInfo.Visibility = Visibility.Collapsed; return; }
        if (_hasPlayed) ShowBuffering($"Buffering {cache:0}%");
    }

    private void OnError()
    {
        if (_req == null) return;
        // Live streams drop now and then; reconnect a few times before giving up.
        if (_req.IsLive && _hasPlayed && _reconnects < 5)
        {
            _reconnects++;
            DelayThen(TimeSpan.FromSeconds(Math.Min(8, _reconnects * 2)), StartCurrentUrl);
            return;
        }
        if (_urlIndex + 1 < _req.Urls.Count)
        {
            _urlIndex++;
            StartCurrentUrl();
            return;
        }
        var msg = _req.Kind switch
        {
            PlayKind.Live => "This channel isn't playing right now. It may be off air, or your line may be in use on another screen.",
            PlayKind.Catchup => "This programme isn't in the archive any more, or the channel doesn't keep catch-up.",
            _ => "This title won't play right now. The server may not have the file, or your line may be in use on another screen.",
        };
        ShowError(msg);
        PlaybackFailed?.Invoke(this, msg);
    }

    private void OnEnd()
    {
        if (_req == null) return;
        if (_req.IsLive)
        {
            // A live stream "ending" is the server closing the connection.
            if (_reconnects < 5) { _reconnects++; DelayThen(TimeSpan.FromSeconds(1), StartCurrentUrl); }
            else ShowError("The channel stopped sending. Try again in a moment.");
            return;
        }
        if (_req.ProgressKey.Length > 0 && _mp != null)
        {
            var len = Math.Max(_mp.Length, 1);
            AppServices.User?.SaveProgress(_req.ProgressKey, ProgressTitle(), _req.Image, _req.SeriesId, len, len);
        }
        if (_req.Episodes != null && _req.EpisodeIndex + 1 < _req.Episodes.Count) { ShowUpNext(); return; }
        Close();
    }

    private void DelayThen(TimeSpan delay, Action a)
    {
        var t = DispatcherQueue.CreateTimer();
        t.Interval = delay;
        t.IsRepeating = false;
        t.Tick += (_, _) => a();
        t.Start();
    }

    // ------------------------------------------------------------- live info

    private async Task LoadNowPlayingAsync(PlayRequest req)
    {
        if (req.Channel == null || AppServices.Line == null) return;
        try
        {
            var rows = await AppServices.Guide.UpcomingAsync(AppServices.Line, req.Channel.StreamId);
            if (_req != req) return;
            var (now, next) = EnkTel.Core.Epg.GuideService.NowNext(rows, DateTimeOffset.UtcNow);
            var parts = new List<string>();
            if (now != null) parts.Add($"{now.Start.ToLocalTime():HH:mm}–{now.End.ToLocalTime():HH:mm}  {now.Title}");
            if (next != null) parts.Add($"Next {next.Start.ToLocalTime():HH:mm}  {next.Title}");
            req.Subtitle = string.Join("     ", parts);
            SubtitleText.Text = req.Subtitle;
        }
        catch (Exception e) { Log.Error("now playing", e); }
    }

    // ----------------------------------------------------------------- ticks

    private void OnTick()
    {
        if (_mp == null || _req == null) return;
        if (_req.CanSeek)
        {
            var len = _mp.Length;
            var t = _mp.Time;
            if (len > 0)
            {
                _settingSeek = true;
                SeekBar.Value = Math.Clamp(t * 1000.0 / len, 0, 1000);
                _settingSeek = false;
                TimeText.Text = Fmt(t);
                DurationText.Text = Fmt(len);
            }
            SaveProgress(force: false);
        }
        if (_media != null && _mp.IsPlaying && ++_ticks % 4 == 0) UpdateStats();
    }

    private void UpdateStats()
    {
        try
        {
            var v = _media!.Tracks.FirstOrDefault(t => t.TrackType == TrackType.Video);
            var a = _media.Tracks.FirstOrDefault(t => t.TrackType == TrackType.Audio && (int)t.Id == _mp!.AudioTrack);
            if (a.TrackType != TrackType.Audio) a = _media.Tracks.FirstOrDefault(t => t.TrackType == TrackType.Audio);
            var parts = new List<string>();
            if (v.TrackType == TrackType.Video && v.Data.Video.Width > 0) parts.Add($"{v.Data.Video.Width}×{v.Data.Video.Height}");
            if (v.TrackType == TrackType.Video) parts.Add(CodecName(v.Codec));
            if (a.TrackType == TrackType.Audio) parts.Add($"{CodecName(a.Codec)} {a.Data.Audio.Channels}ch");
            var kbps = _media.Statistics.InputBitrate * 8000;
            if (kbps > 1) parts.Add($"{kbps / 1000:0.0} Mbit/s");
            StatsText.Text = string.Join("  ·  ", parts);
        }
        catch { /* stats are a nicety */ }
    }

    private static string CodecName(uint fourcc)
    {
        var s = System.Text.Encoding.ASCII.GetString(BitConverter.GetBytes(fourcc)).Trim('\0', ' ');
        return s switch
        {
            "h264" => "H.264", "hevc" => "HEVC", "av01" => "AV1", "mpgv" => "MPEG-2", "VP90" => "VP9",
            "a52 " or "a52" => "Dolby Digital", "eac3" => "Dolby Digital+", "dts " or "dts" => "DTS", "trhd" => "TrueHD",
            "mp4a" => "AAC", "mpga" => "MP2", "Opus" or "opus" => "Opus",
            _ => s.ToUpperInvariant(),
        };
    }

    private void SaveProgress(bool force)
    {
        if (_mp == null || _req == null || _req.ProgressKey.Length == 0 || !_hasPlayed) return;
        var now = Environment.TickCount64;
        if (!force && now - _lastProgressSave < 10_000) return;
        _lastProgressSave = now;
        var len = _mp.Length;
        var t = _mp.Time;
        if (len > 0 && t > 0) AppServices.User?.SaveProgress(_req.ProgressKey, ProgressTitle(), _req.Image, _req.SeriesId, t, len);
    }

    private string ProgressTitle() => _req is { Kind: PlayKind.Episode } r ? $"{r.SeriesName} · {r.Subtitle}" : _req?.Title ?? "";

    private void UpdateSeekVisibility()
    {
        if (_req == null || _mp == null) return;
        var seekable = _req.CanSeek && _mp.IsSeekable;
        SeekBar.IsEnabled = seekable;
        BackSeekButton.IsEnabled = ForwardSeekButton.IsEnabled = seekable;
    }

    private static string Fmt(long ms)
    {
        var t = TimeSpan.FromMilliseconds(Math.Max(0, ms));
        return t.TotalHours >= 1 ? t.ToString(@"h\:mm\:ss") : t.ToString(@"m\:ss");
    }

    // ------------------------------------------------------------ status UI

    private void ShowBuffering(string text)
    {
        CenterInfo.Visibility = Visibility.Visible;
        Spinner.IsActive = true;
        Spinner.Visibility = Visibility.Visible;
        RetryButton.Visibility = Visibility.Collapsed;
        StatusText.Text = text;
    }

    private void ShowError(string text)
    {
        CenterInfo.Visibility = Visibility.Visible;
        Spinner.IsActive = false;
        Spinner.Visibility = Visibility.Collapsed;
        RetryButton.Visibility = Visibility.Visible;
        StatusText.Text = text;
        ShowChrome();
        AppServices.Downloads?.Hold(false);
    }

    private void Retry_Click(object sender, RoutedEventArgs e)
    {
        if (_req == null) return;
        _urlIndex = 0; _reconnects = 0;
        StartCurrentUrl();
    }

    private void ShowChrome()
    {
        Chrome.Opacity = 1;
        ScheduleHide();
    }

    private void ScheduleHide()
    {
        _hide.Stop();
        _hide.Start();
    }

    private void OnPointerMoved(object sender, PointerRoutedEventArgs e) => ShowChrome();

    private void OnPointerPressed(object sender, PointerRoutedEventArgs e)
    {
        Focus(FocusState.Pointer);
        ShowChrome();
    }

    private void OnDoubleTapped(object sender, DoubleTappedRoutedEventArgs e)
    {
        if (e.OriginalSource is FrameworkElement fe && fe.Parent is Button) return;
        ToggleFullScreen();
    }

    // -------------------------------------------------------------- controls

    private void PlayPause_Click(object sender, RoutedEventArgs e) => TogglePause();

    private void TogglePause()
    {
        if (_mp == null) return;
        if (_mp.IsPlaying) { if (_mp.CanPause) _mp.Pause(); }
        else if (_req != null && (_mp.State is VLCState.Ended or VLCState.Error or VLCState.Stopped)) StartCurrentUrl();
        else _mp.SetPause(false);
        ShowChrome();
    }

    private void Back10_Click(object sender, RoutedEventArgs e) => SeekBy(-10_000);
    private void Forward30_Click(object sender, RoutedEventArgs e) => SeekBy(30_000);

    private void SeekBy(long ms)
    {
        if (_mp == null || _req?.CanSeek != true || !_mp.IsSeekable) return;
        _mp.Time = Math.Clamp(_mp.Time + ms, 0, Math.Max(0, _mp.Length - 1000));
        ShowChrome();
    }

    private void SeekBar_ValueChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        if (_settingSeek || _mp == null || !_mp.IsSeekable) return;
        if (Math.Abs(e.NewValue - e.OldValue) < 2) return;
        _mp.Position = (float)(e.NewValue / 1000.0);
        ShowChrome();
    }

    private void SeekBar_PointerCaptureLost(object sender, PointerRoutedEventArgs e) => ShowChrome();

    private void Volume_ValueChanged(object sender, Microsoft.UI.Xaml.Controls.Primitives.RangeBaseValueChangedEventArgs e)
    {
        var v = (int)e.NewValue;
        if (_mp != null) _mp.Volume = v;
        AppServices.Settings.Volume = v;
        VolumeIcon.Glyph = v == 0 ? "\uE74F" : v < 40 ? "\uE993" : "\uE767";
    }

    private void Mute_Click(object sender, RoutedEventArgs e) => ToggleMute();

    private void ToggleMute()
    {
        if (_mp == null) return;
        _mp.Mute = !_mp.Mute;
        MuteButton.IsChecked = _mp.Mute;
        VolumeIcon.Glyph = _mp.Mute ? "\uE74F" : "\uE767";
    }

    private void Prev_Click(object sender, RoutedEventArgs e) => Step(-1);
    private void Next_Click(object sender, RoutedEventArgs e) => Step(+1);

    /// <summary>Channel up/down for live, previous/next episode for a series.</summary>
    private void Step(int delta)
    {
        if (_req == null) return;
        if (_req.IsLive && _req.Channel != null)
        {
            var list = ZapList();
            if (list.Count < 2) return;
            var i = list.FindIndex(c => c.StreamId == _req.Channel.StreamId);
            var next = list[((i < 0 ? 0 : i) + delta + list.Count) % list.Count];
            App.Main?.Play(Playback.ForChannel(next, list));
        }
        else if (_req.Episodes != null)
        {
            var i = _req.EpisodeIndex + delta;
            if (i < 0 || i >= _req.Episodes.Count) return;
            var s = AppServices.Catalog?.Series(_req.SeriesId) ?? new SeriesItem { SeriesId = _req.SeriesId, Name = _req.SeriesName, Cover = _req.SeriesCover };
            App.Main?.Play(Playback.ForEpisode(s, _req.Episodes, i, resume: true));
        }
    }

    private List<LiveChannel> ZapList()
    {
        if (_req?.ChannelList is { Count: > 1 } l) return l.ToList();
        var ch = _req?.Channel;
        var cat = AppServices.Catalog;
        if (ch == null || cat == null) return new List<LiveChannel>();
        return cat.ChannelsIn(ch.CategoryId).ToList();
    }

    private void Channels_Click(object sender, RoutedEventArgs e) => ToggleChannelPanel();

    private void ToggleChannelPanel()
    {
        if (_req?.IsLive != true) return;
        if (ChannelPanel.Visibility == Visibility.Visible) { ChannelPanel.Visibility = Visibility.Collapsed; return; }
        var list = ZapList();
        ChannelList.ItemsSource = list;
        var cur = list.FirstOrDefault(c => c.StreamId == _req.Channel?.StreamId);
        ChannelPanel.Visibility = Visibility.Visible;
        if (cur != null) { ChannelList.SelectedItem = cur; ChannelList.ScrollIntoView(cur, ScrollIntoViewAlignment.Leading); }
        ChannelList.Focus(FocusState.Programmatic);
        Chrome.Opacity = 1;
    }

    private void ChannelList_ItemClick(object sender, ItemClickEventArgs e)
    {
        if (e.ClickedItem is LiveChannel ch) App.Main?.Play(Playback.ForChannel(ch, ChannelList.ItemsSource as IReadOnlyList<LiveChannel>));
    }

    private void AudioMenu_Opening(object? sender, object e)
    {
        AudioMenu.Items.Clear();
        if (_mp == null) return;
        var current = _mp.AudioTrack;
        foreach (var t in _mp.AudioTrackDescription)
        {
            if (t.Id < 0) continue; // "Disable"
            var item = new ToggleMenuFlyoutItem { Text = string.IsNullOrWhiteSpace(t.Name) ? $"Track {t.Id}" : t.Name, IsChecked = t.Id == current };
            var id = t.Id;
            item.Click += (_, _) => _mp.SetAudioTrack(id);
            AudioMenu.Items.Add(item);
        }
        if (AudioMenu.Items.Count == 0) AudioMenu.Items.Add(new MenuFlyoutItem { Text = "No audio tracks", IsEnabled = false });
        AudioMenu.Items.Add(new MenuFlyoutSeparator());
        foreach (var (label, delay) in new[] { ("Audio in sync", 0L), ("Audio 0.5 s later", 500_000L), ("Audio 0.5 s earlier", -500_000L) })
        {
            var item = new ToggleMenuFlyoutItem { Text = label, IsChecked = _mp.AudioDelay == delay };
            item.Click += (_, _) => _mp.SetAudioDelay(delay);
            AudioMenu.Items.Add(item);
        }
    }

    private void SubtitleMenu_Opening(object? sender, object e)
    {
        SubtitleMenu.Items.Clear();
        if (_mp == null) return;
        var current = _mp.Spu;
        var off = new ToggleMenuFlyoutItem { Text = "Off", IsChecked = current < 0 };
        off.Click += (_, _) => _mp.SetSpu(-1);
        SubtitleMenu.Items.Add(off);
        foreach (var t in _mp.SpuDescription)
        {
            if (t.Id < 0) continue;
            var item = new ToggleMenuFlyoutItem { Text = string.IsNullOrWhiteSpace(t.Name) ? $"Track {t.Id}" : t.Name, IsChecked = t.Id == current };
            var id = t.Id;
            item.Click += (_, _) => _mp.SetSpu(id);
            SubtitleMenu.Items.Add(item);
        }
        SubtitleMenu.Items.Add(new MenuFlyoutSeparator());
        var load = new MenuFlyoutItem { Text = "Load from file…" };
        load.Click += async (_, _) => await LoadSubtitleFileAsync();
        SubtitleMenu.Items.Add(load);
    }

    private async Task LoadSubtitleFileAsync()
    {
        if (_mp == null || App.Main == null) return;
        var picker = new FileOpenPicker();
        WinRT.Interop.InitializeWithWindow.Initialize(picker, WinRT.Interop.WindowNative.GetWindowHandle(App.Main));
        foreach (var ext in new[] { ".srt", ".ass", ".ssa", ".vtt", ".sub" }) picker.FileTypeFilter.Add(ext);
        var file = await picker.PickSingleFileAsync();
        if (file == null) return;
        _mp.AddSlave(MediaSlaveType.Subtitle, new Uri(file.Path).AbsoluteUri, true);
    }

    private void PictureMenu_Opening(object? sender, object e)
    {
        PictureMenu.Items.Clear();
        if (_mp == null) return;
        var current = _mp.AspectRatio;
        foreach (var (label, ratio) in new[] { ("Original", (string?)null), ("16:9", "16:9"), ("4:3", "4:3"), ("21:9", "64:27"), ("Fill window", "fill") })
        {
            var r = ratio == "fill" ? $"{Math.Max(1, (int)ActualWidth)}:{Math.Max(1, (int)ActualHeight)}" : ratio;
            var item = new ToggleMenuFlyoutItem { Text = label, IsChecked = current == r || (current == null && ratio == null) };
            item.Click += (_, _) => { _mp.AspectRatio = r; _mp.Scale = 0; };
            PictureMenu.Items.Add(item);
        }
        PictureMenu.Items.Add(new MenuFlyoutSeparator());
        var shot = new MenuFlyoutItem { Text = "Save a snapshot" };
        shot.Click += (_, _) => Snapshot();
        PictureMenu.Items.Add(shot);
    }

    private void Snapshot()
    {
        if (_mp == null) return;
        var dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "EnkTel");
        Directory.CreateDirectory(dir);
        var path = Path.Combine(dir, $"EnkTel {DateTime.Now:yyyy-MM-dd HH.mm.ss}.png");
        var ok = _mp.TakeSnapshot(0, path, 0, 0);
        App.Main?.ShowBanner(ok ? "Snapshot saved" : "Couldn't save a snapshot", ok ? path : "The player had no picture to save.", ok ? InfoBarSeverity.Success : InfoBarSeverity.Warning);
    }

    private void Pip_Click(object sender, RoutedEventArgs e) => TogglePip();
    private void TogglePip() { if (App.Main is { } m) m.SetCompact(!m.IsCompact); }

    private void FullScreen_Click(object sender, RoutedEventArgs e) => ToggleFullScreen();

    private void ToggleFullScreen()
    {
        if (App.Main is not { } m) return;
        if (m.IsCompact) m.SetCompact(false);
        m.SetFullScreen(!m.IsFullScreen);
        FullScreenIcon.Glyph = m.IsFullScreen ? "\uE73F" : "\uE740";
    }

    private void Close_Click(object sender, RoutedEventArgs e) => Close();

    // --------------------------------------------------------------- up next

    private void ShowUpNext()
    {
        var next = _req!.Episodes![_req.EpisodeIndex + 1];
        _upNextCountdown = 10;
        UpNextText.Text = $"Next: {Playback.EpisodeLabel(next)}\nStarts in {_upNextCountdown} s";
        UpNextCard.Visibility = Visibility.Visible;
        ShowChrome();
        _upNext.Start();
    }

    private void UpNextTick()
    {
        if (UpNextCard.Visibility != Visibility.Visible) { _upNext.Stop(); return; }
        _upNextCountdown--;
        if (_upNextCountdown <= 0) { _upNext.Stop(); Step(+1); return; }
        var next = _req!.Episodes![_req.EpisodeIndex + 1];
        UpNextText.Text = $"Next: {Playback.EpisodeLabel(next)}\nStarts in {_upNextCountdown} s";
    }

    private void HideUpNext() { _upNext.Stop(); UpNextCard.Visibility = Visibility.Collapsed; }
    private void UpNextPlay_Click(object sender, RoutedEventArgs e) { HideUpNext(); Step(+1); }
    private void UpNextCancel_Click(object sender, RoutedEventArgs e) { HideUpNext(); Close(); }

    // -------------------------------------------------------------- keyboard

    private void OnKeyDown(object sender, KeyRoutedEventArgs e)
    {
        if (e.OriginalSource is TextBox) return;
        var handled = true;
        switch (e.Key)
        {
            case VirtualKey.Space: TogglePause(); break;
            case VirtualKey.Escape:
                if (ChannelPanel.Visibility == Visibility.Visible) ChannelPanel.Visibility = Visibility.Collapsed;
                else if (App.Main?.IsCompact == true) App.Main.SetCompact(false);
                else if (App.Main?.IsFullScreen == true) ToggleFullScreen();
                else Close();
                break;
            case VirtualKey.F: case VirtualKey.F11: ToggleFullScreen(); break;
            case VirtualKey.M: ToggleMute(); break;
            case VirtualKey.L: ToggleChannelPanel(); break;
            case VirtualKey.P: TogglePip(); break;
            case VirtualKey.Left: SeekBy(-10_000); break;
            case VirtualKey.Right: SeekBy(30_000); break;
            case VirtualKey.PageUp: Step(-1); break;
            case VirtualKey.PageDown: Step(+1); break;
            case VirtualKey.Up when ChannelPanel.Visibility != Visibility.Visible:
                if (_req?.IsLive == true) Step(-1); else VolumeSlider.Value = Math.Min(125, VolumeSlider.Value + 5);
                break;
            case VirtualKey.Down when ChannelPanel.Visibility != Visibility.Visible:
                if (_req?.IsLive == true) Step(+1); else VolumeSlider.Value = Math.Max(0, VolumeSlider.Value - 5);
                break;
            default: handled = false; break;
        }
        if (handled) { e.Handled = true; ShowChrome(); }
    }

    // ------------------------------------------------------------- lifecycle

    public void Stop()
    {
        SaveProgress(force: true);
        _tick.Stop();
        HideUpNext();
        var mp = _mp;
        var media = _media;
        _media = null;
        _req = null;
        // Stop can block for a moment while libVLC closes the connection.
        if (mp != null) _stopping = Task.Run(() => { try { mp.Stop(); } catch { } media?.Dispose(); });
        AppServices.Downloads?.Hold(false);
        AppServices.Settings.Volume = (int)VolumeSlider.Value;
        AppServices.Store.Save();
    }

    private void Close()
    {
        Stop();
        App.Main?.PlayerClosed();
    }

    /// <summary>
    /// Releases libVLC for good, on window close or app exit. The order
    /// matters: disposing the player while a background Stop is still running,
    /// or while the VideoView still renders into it, crashes the process on
    /// exit. So wait for any Stop, detach the view, then dispose.
    /// </summary>
    public void Shutdown()
    {
        if (_vlc == null && _mp == null) return;
        Stop();
        try { _stopping?.Wait(TimeSpan.FromSeconds(5)); } catch { }
        var mp = _mp; var vlc = _vlc;
        _mp = null; _vlc = null;
        try { Video.MediaPlayer = null; } catch { }
        try { mp?.Dispose(); } catch (Exception e) { Log.Error("dispose player", e); }
        try { vlc?.Dispose(); } catch (Exception e) { Log.Error("dispose libVLC", e); }
    }
}
