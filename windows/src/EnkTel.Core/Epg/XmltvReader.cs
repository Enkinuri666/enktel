using System.Globalization;
using System.IO.Compression;
using System.Xml;

namespace EnkTel.Core.Epg;

/// <summary>
/// Streams an XMLTV guide (<c>xmltv.php</c>, plain or gzipped) and keeps only
/// the programmes inside a time window for the channels asked for.
///
/// A full Eagle 4K guide is far larger than any screen needs, so it is read
/// once with an XmlReader and never loaded as a document.
/// </summary>
public static class XmltvReader
{
    public static async Task<Dictionary<string, List<Programme>>> ReadAsync(
        Stream input,
        ISet<string>? channelIds,
        DateTimeOffset from,
        DateTimeOffset to,
        CancellationToken ct = default)
    {
        var result = new Dictionary<string, List<Programme>>(StringComparer.OrdinalIgnoreCase);
        var stream = await MaybeGunzipAsync(input, ct).ConfigureAwait(false);
        var settings = new XmlReaderSettings
        {
            Async = true,
            DtdProcessing = DtdProcessing.Ignore,
            XmlResolver = null,
            IgnoreComments = true,
            IgnoreWhitespace = true,
            CheckCharacters = false,
        };
        using var reader = XmlReader.Create(stream, settings);
        while (await reader.ReadAsync().ConfigureAwait(false))
        {
            ct.ThrowIfCancellationRequested();
            if (reader.NodeType != XmlNodeType.Element || reader.Name != "programme") continue;
            var channel = reader.GetAttribute("channel") ?? "";
            var start = ParseTime(reader.GetAttribute("start"));
            var stop = ParseTime(reader.GetAttribute("stop"));
            var wanted = channelIds is null || channelIds.Contains(channel);
            if (!wanted || start is null || stop is null || stop <= from || start >= to || stop <= start)
            {
                await reader.SkipAsync().ConfigureAwait(false);
                continue;
            }
            string title = "", desc = "", cat = "";
            using (var sub = reader.ReadSubtree())
            {
                while (await sub.ReadAsync().ConfigureAwait(false))
                {
                    if (sub.NodeType != XmlNodeType.Element) continue;
                    switch (sub.Name)
                    {
                        case "title" when title.Length == 0: title = (await sub.ReadElementContentAsStringAsync().ConfigureAwait(false)).Trim(); break;
                        case "desc" when desc.Length == 0: desc = (await sub.ReadElementContentAsStringAsync().ConfigureAwait(false)).Trim(); break;
                        case "category" when cat.Length == 0: cat = (await sub.ReadElementContentAsStringAsync().ConfigureAwait(false)).Trim(); break;
                    }
                }
            }
            if (!result.TryGetValue(channel, out var list)) result[channel] = list = new List<Programme>();
            list.Add(new Programme { ChannelId = channel, Title = title, Description = desc, Category = cat, Start = start.Value, End = stop.Value });
        }
        foreach (var l in result.Values) l.Sort((a, b) => a.Start.CompareTo(b.Start));
        return result;
    }

    /// <summary>XMLTV time: "20261224183000 +0100", offset optional (then UTC).</summary>
    public static DateTimeOffset? ParseTime(string? s)
    {
        if (string.IsNullOrWhiteSpace(s)) return null;
        var t = s.Trim();
        var parts = t.Split(' ', StringSplitOptions.RemoveEmptyEntries);
        var stamp = parts[0];
        if (stamp.Length < 12) return null;
        if (stamp.Length > 14) stamp = stamp[..14];
        var fmt = stamp.Length == 14 ? "yyyyMMddHHmmss" : "yyyyMMddHHmm";
        if (!DateTime.TryParseExact(stamp, fmt, CultureInfo.InvariantCulture, DateTimeStyles.None, out var dt)) return null;
        var offset = TimeSpan.Zero;
        if (parts.Length > 1 && parts[1].Length == 5 && (parts[1][0] is '+' or '-') &&
            int.TryParse(parts[1].AsSpan(1, 2), out var hh) && int.TryParse(parts[1].AsSpan(3, 2), out var mm))
        {
            offset = new TimeSpan(hh, mm, 0);
            if (parts[1][0] == '-') offset = -offset;
        }
        return new DateTimeOffset(dt, offset);
    }

    private static async Task<Stream> MaybeGunzipAsync(Stream s, CancellationToken ct)
    {
        var buffered = new BufferedStream(s, 64 * 1024);
        var head = new byte[2];
        var n = await buffered.ReadAsync(head.AsMemory(0, 2), ct).ConfigureAwait(false);
        var rest = new ConcatStream(head.AsSpan(0, n).ToArray(), buffered);
        return n == 2 && head[0] == 0x1F && head[1] == 0x8B ? new GZipStream(rest, CompressionMode.Decompress) : rest;
    }

    private sealed class ConcatStream : Stream
    {
        private readonly byte[] _head; private int _pos; private readonly Stream _tail;
        public ConcatStream(byte[] head, Stream tail) { _head = head; _tail = tail; }
        public override bool CanRead => true; public override bool CanSeek => false; public override bool CanWrite => false;
        public override long Length => throw new NotSupportedException();
        public override long Position { get => throw new NotSupportedException(); set => throw new NotSupportedException(); }
        public override void Flush() { }
        public override int Read(byte[] buffer, int offset, int count)
        {
            if (_pos < _head.Length) { var k = Math.Min(count, _head.Length - _pos); Array.Copy(_head, _pos, buffer, offset, k); _pos += k; return k; }
            return _tail.Read(buffer, offset, count);
        }
        public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken ct = default)
        {
            if (_pos < _head.Length) { var k = Math.Min(buffer.Length, _head.Length - _pos); _head.AsMemory(_pos, k).CopyTo(buffer); _pos += k; return k; }
            return await _tail.ReadAsync(buffer, ct).ConfigureAwait(false);
        }
        public override long Seek(long o, SeekOrigin so) => throw new NotSupportedException();
        public override void SetLength(long v) => throw new NotSupportedException();
        public override void Write(byte[] b, int o, int c) => throw new NotSupportedException();
    }
}
