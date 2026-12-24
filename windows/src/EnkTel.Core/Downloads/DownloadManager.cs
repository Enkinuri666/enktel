using System.Net;
using System.Net.Http.Headers;
using EnkTel.Core.Library;
using EnkTel.Core.Util;

namespace EnkTel.Core.Downloads;

public enum DownloadState { Queued, Downloading, Paused, Completed, Failed, Cancelled }

public sealed class DownloadItem
{
    public string Id { get; set; } = Guid.NewGuid().ToString("N");
    /// <summary>"movie:123" or "episode:456"; lets the app find the file for a title.</summary>
    public string Key { get; set; } = "";
    public string Title { get; set; } = "";
    public string Image { get; set; } = "";
    public string Url { get; set; } = "";
    public string FilePath { get; set; } = "";
    public long TotalBytes { get; set; }
    public long ReceivedBytes { get; set; }
    public DownloadState State { get; set; } = DownloadState.Queued;
    public string Error { get; set; } = "";
    public DateTimeOffset AddedAt { get; set; } = DateTimeOffset.UtcNow;
    /// <summary>Bytes per second over the last few seconds; not saved.</summary>
    [System.Text.Json.Serialization.JsonIgnore] public double Speed { get; set; }

    public double Fraction => TotalBytes > 0 ? Math.Clamp((double)ReceivedBytes / TotalBytes, 0, 1) : 0;
    public string PartPath => FilePath + ".part";
}

/// <summary>
/// Downloads films and episodes for offline viewing.
///
/// - One file at a time. An IPTV line allows a fixed number of connections
///   (often one), and a second parallel download, or a download running
///   while the subscriber watches, gets the line refused or the stream cut.
///   <see cref="Hold"/> pauses the queue while something is playing.
/// - Resumes with an HTTP Range request from the byte it reached, after a
///   network drop, a pause, or the app being closed. A server that ignores
///   Range (answers 200 instead of 206) restarts the file rather than
///   appending a second copy to the first.
/// - Writes to "name.ext.part" and renames when complete, so a half file is
///   never mistaken for a finished one.
/// - The queue is saved, so it survives a restart.
/// </summary>
public sealed class DownloadManager : IDisposable
{
    private readonly HttpClient _http;
    private readonly string _queuePath = Path.Combine(AppPaths.Data, "downloads.json");
    private readonly object _lock = new();
    private readonly List<DownloadItem> _items;
    private readonly SemaphoreSlim _wake = new(0);
    private readonly CancellationTokenSource _life = new();
    private CancellationTokenSource? _current;
    private DownloadItem? _active;
    private bool _held;
    private readonly Func<string> _folder;
    private readonly Func<string, string> _redact;

    /// <summary>Raised on any change. May fire on a worker thread.</summary>
    public event EventHandler<DownloadItem?>? Changed;

    public DownloadManager(HttpClient http, Func<string> folder, Func<string, string>? redact = null)
    {
        _http = http;
        _folder = folder;
        _redact = redact ?? (s => s);
        _items = JsonStore.Load<List<DownloadItem>>(_queuePath) ?? new List<DownloadItem>();
        foreach (var i in _items.Where(i => i.State == DownloadState.Downloading)) i.State = DownloadState.Queued;
        _ = Task.Run(RunAsync);
    }

    public IReadOnlyList<DownloadItem> Items { get { lock (_lock) return _items.ToList(); } }

    public DownloadItem? Find(string key) { lock (_lock) return _items.FirstOrDefault(i => i.Key == key && i.State != DownloadState.Cancelled); }

    /// <summary>Path of a finished download for this title, if it is still on disk.</summary>
    public string? CompletedFile(string key)
    {
        var i = Find(key);
        return i is { State: DownloadState.Completed } && File.Exists(i.FilePath) ? i.FilePath : null;
    }

    public DownloadItem Enqueue(string key, string title, string image, string url, string extension)
    {
        lock (_lock)
        {
            var existing = _items.FirstOrDefault(i => i.Key == key && i.State is not DownloadState.Cancelled and not DownloadState.Failed);
            if (existing != null) return existing;
            var folder = _folder();
            Directory.CreateDirectory(folder);
            var path = UniquePath(Path.Combine(folder, SafeFileName.Make(title, extension)));
            var item = new DownloadItem { Key = key, Title = title, Image = image, Url = url, FilePath = path };
            _items.Add(item);
            PersistLocked();
            Notify(item);
            _wake.Release();
            return item;
        }
    }

    public void Pause(string id) => Update(id, i =>
    {
        if (i.State is DownloadState.Queued or DownloadState.Downloading)
        {
            i.State = DownloadState.Paused;
            if (_active == i) _current?.Cancel();
        }
    });

    public void Resume(string id) => Update(id, i =>
    {
        if (i.State is DownloadState.Paused or DownloadState.Failed) { i.State = DownloadState.Queued; i.Error = ""; _wake.Release(); }
    });

    public void Cancel(string id, bool deleteFile = true) => Update(id, i =>
    {
        var wasActive = _active == i;
        i.State = DownloadState.Cancelled;
        if (wasActive) _current?.Cancel();
        if (deleteFile) TryDelete(i.PartPath);
    });

    public void Remove(string id, bool deleteFile)
    {
        DownloadItem? item;
        lock (_lock)
        {
            item = _items.FirstOrDefault(i => i.Id == id);
            if (item == null) return;
            if (_active == item) _current?.Cancel();
            _items.Remove(item);
            PersistLocked();
        }
        TryDelete(item.PartPath);
        if (deleteFile) TryDelete(item.FilePath);
        Notify(null);
    }

    /// <summary>Pause the whole queue while playback holds the line, and carry on afterwards.</summary>
    public void Hold(bool held)
    {
        lock (_lock)
        {
            if (_held == held) return;
            _held = held;
            if (held && _active != null)
            {
                _active.State = DownloadState.Queued; // goes back to the front, not to Paused
                _current?.Cancel();
            }
        }
        if (!held) _wake.Release();
        Notify(null);
    }

    public bool IsHeld { get { lock (_lock) return _held; } }

    private void Update(string id, Action<DownloadItem> act)
    {
        DownloadItem? item;
        lock (_lock)
        {
            item = _items.FirstOrDefault(i => i.Id == id);
            if (item == null) return;
            act(item);
            PersistLocked();
        }
        Notify(item);
    }

    private async Task RunAsync()
    {
        while (!_life.IsCancellationRequested)
        {
            DownloadItem? next;
            lock (_lock)
            {
                next = _held ? null : _items.FirstOrDefault(i => i.State == DownloadState.Queued);
                if (next != null)
                {
                    _active = next;
                    next.State = DownloadState.Downloading;
                    _current = CancellationTokenSource.CreateLinkedTokenSource(_life.Token);
                    PersistLocked();
                }
            }
            if (next == null)
            {
                try { await _wake.WaitAsync(TimeSpan.FromSeconds(30), _life.Token).ConfigureAwait(false); }
                catch (OperationCanceledException) { return; }
                continue;
            }
            Notify(next);
            await DownloadAsync(next, _current!.Token).ConfigureAwait(false);
            lock (_lock) { _active = null; PersistLocked(); }
            // A cancel while the file was open could not delete it then.
            if (next.State == DownloadState.Cancelled) TryDelete(next.PartPath);
            Notify(next);
        }
    }

    private async Task DownloadAsync(DownloadItem item, CancellationToken ct)
    {
        var attempts = 0;
        while (true)
        {
            try
            {
                await TransferAsync(item, ct).ConfigureAwait(false);
                lock (_lock)
                {
                    File.Move(item.PartPath, item.FilePath, true);
                    item.State = DownloadState.Completed;
                    item.Speed = 0;
                }
                return;
            }
            catch (OperationCanceledException)
            {
                // Paused, cancelled, held, or the app is closing: state already says which.
                lock (_lock)
                {
                    if (item.State == DownloadState.Downloading) item.State = DownloadState.Queued;
                    item.Speed = 0;
                }
                return;
            }
            catch (Exception e) when (e is HttpRequestException or IOException)
            {
                attempts++;
                if (attempts >= 5 || e is HttpRequestException { StatusCode: HttpStatusCode.NotFound or HttpStatusCode.Forbidden or HttpStatusCode.Unauthorized })
                {
                    lock (_lock) { item.State = DownloadState.Failed; item.Error = Friendly(e); item.Speed = 0; }
                    return;
                }
                // Network blip: wait and carry on from where the file reached.
                try { await Task.Delay(TimeSpan.FromSeconds(Math.Min(60, 5 * attempts)), ct).ConfigureAwait(false); }
                catch (OperationCanceledException) { lock (_lock) { if (item.State == DownloadState.Downloading) item.State = DownloadState.Queued; } return; }
            }
        }
    }

    private async Task TransferAsync(DownloadItem item, CancellationToken ct)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(item.FilePath)!);
        var have = File.Exists(item.PartPath) ? new FileInfo(item.PartPath).Length : 0;
        using var req = new HttpRequestMessage(HttpMethod.Get, item.Url);
        if (have > 0) req.Headers.Range = new RangeHeaderValue(have, null);
        using var resp = await _http.SendAsync(req, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);

        if (resp.StatusCode == HttpStatusCode.RequestedRangeNotSatisfiable && have > 0)
        {
            // We already have every byte.
            lock (_lock) { item.ReceivedBytes = have; if (item.TotalBytes == 0) item.TotalBytes = have; }
            return;
        }
        resp.EnsureSuccessStatusCode();

        var append = have > 0 && resp.StatusCode == HttpStatusCode.PartialContent;
        if (!append) have = 0;
        var length = resp.Content.Headers.ContentLength;
        var total = resp.Content.Headers.ContentRange?.Length ?? (length.HasValue ? length.Value + have : 0);
        lock (_lock) { item.TotalBytes = total; item.ReceivedBytes = have; }

        await using var src = await resp.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
        await using var dst = new FileStream(item.PartPath, append ? FileMode.Append : FileMode.Create, FileAccess.Write, FileShare.Read, 1 << 20, true);
        var buffer = new byte[1 << 18];
        var lastTick = Environment.TickCount64;
        long sinceTick = 0;
        while (true)
        {
            var n = await src.ReadAsync(buffer, ct).ConfigureAwait(false);
            if (n == 0) break;
            await dst.WriteAsync(buffer.AsMemory(0, n), ct).ConfigureAwait(false);
            sinceTick += n;
            var now = Environment.TickCount64;
            lock (_lock) item.ReceivedBytes += n;
            if (now - lastTick >= 1000)
            {
                lock (_lock) item.Speed = item.Speed <= 0 ? sinceTick * 1000.0 / (now - lastTick) : item.Speed * 0.6 + sinceTick * 1000.0 / (now - lastTick) * 0.4;
                lastTick = now; sinceTick = 0;
                Notify(item);
            }
        }
        if (item.TotalBytes > 0 && item.ReceivedBytes < item.TotalBytes)
            throw new IOException("The connection closed before the file finished.");
    }

    private string Friendly(Exception e) => e switch
    {
        HttpRequestException { StatusCode: HttpStatusCode.NotFound } => "The server no longer has this file.",
        HttpRequestException { StatusCode: HttpStatusCode.Forbidden or HttpStatusCode.Unauthorized } => "The server refused the download. Your line may not allow downloads, or it is in use on another device.",
        HttpRequestException h when h.StatusCode.HasValue => $"The server answered with an error (HTTP {(int)h.StatusCode}).",
        IOException io when io.Message.Contains("space", StringComparison.OrdinalIgnoreCase) => "The disk is full.",
        _ => _redact(e.Message),
    };

    private static string UniquePath(string path)
    {
        if (!File.Exists(path) && !File.Exists(path + ".part")) return path;
        var dir = Path.GetDirectoryName(path)!;
        var stem = Path.GetFileNameWithoutExtension(path);
        var ext = Path.GetExtension(path);
        for (var n = 2; ; n++)
        {
            var p = Path.Combine(dir, $"{stem} ({n}){ext}");
            if (!File.Exists(p) && !File.Exists(p + ".part")) return p;
        }
    }

    private void PersistLocked() => JsonStore.Save(_queuePath, _items.Where(i => i.State != DownloadState.Cancelled).ToList());

    private void Notify(DownloadItem? i) => Changed?.Invoke(this, i);

    private static void TryDelete(string p)
    {
        try { if (File.Exists(p)) File.Delete(p); } catch (IOException) { } catch (UnauthorizedAccessException) { }
    }

    public void Dispose()
    {
        _life.Cancel();
        lock (_lock) PersistLocked();
    }
}
