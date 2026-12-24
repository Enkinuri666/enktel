using System.Globalization;
using System.Text;
using System.Text.Json;

namespace EnkTel.Core.Util;

/// <summary>
/// Reads Xtream Codes panel JSON the way panels actually write it.
///
/// The same field arrives as a number on one panel, a quoted number on
/// another, an empty string, <c>null</c> or <c>false</c> on a third, and
/// Eagle 4K lines mix all of these within one response. Every read goes
/// through here so a field that comes back in an unexpected shape degrades
/// to a default instead of failing the whole catalogue.
/// </summary>
public static class Lenient
{
    public static JsonElement? Prop(this JsonElement e, string name)
    {
        if (e.ValueKind != JsonValueKind.Object) return null;
        return e.TryGetProperty(name, out var v) ? v : null;
    }

    public static string Str(this JsonElement e, string name, string fallback = "")
    {
        var v = e.Prop(name);
        return v is null ? fallback : AsString(v.Value) ?? fallback;
    }

    public static string? AsString(JsonElement v) => v.ValueKind switch
    {
        JsonValueKind.String => v.GetString(),
        JsonValueKind.Number => v.GetRawText(),
        JsonValueKind.True => "1",
        JsonValueKind.False => "0",
        _ => null,
    };

    public static long Long(this JsonElement e, string name, long fallback = 0)
    {
        var v = e.Prop(name);
        return v is null ? fallback : AsLong(v.Value) ?? fallback;
    }

    public static long? AsLong(JsonElement v)
    {
        switch (v.ValueKind)
        {
            case JsonValueKind.Number:
                if (v.TryGetInt64(out var l)) return l;
                if (v.TryGetDouble(out var d)) return (long)d;
                return null;
            case JsonValueKind.String:
                var s = v.GetString()?.Trim();
                if (string.IsNullOrEmpty(s)) return null;
                if (long.TryParse(s, NumberStyles.Integer, CultureInfo.InvariantCulture, out var ls)) return ls;
                if (double.TryParse(s, NumberStyles.Float, CultureInfo.InvariantCulture, out var ds)) return (long)ds;
                return null;
            case JsonValueKind.True: return 1;
            case JsonValueKind.False: return 0;
            default: return null;
        }
    }

    public static double Double(this JsonElement e, string name, double fallback = 0)
    {
        var v = e.Prop(name);
        if (v is null) return fallback;
        var x = v.Value;
        if (x.ValueKind == JsonValueKind.Number && x.TryGetDouble(out var d)) return d;
        if (x.ValueKind == JsonValueKind.String &&
            double.TryParse(x.GetString(), NumberStyles.Float, CultureInfo.InvariantCulture, out var ds)) return ds;
        return fallback;
    }

    public static bool Bool(this JsonElement e, string name)
    {
        var v = e.Prop(name);
        if (v is null) return false;
        var x = v.Value;
        return x.ValueKind switch
        {
            JsonValueKind.True => true,
            JsonValueKind.Number => x.TryGetInt64(out var l) && l != 0,
            JsonValueKind.String => x.GetString()?.Trim().ToLowerInvariant() is "1" or "true" or "yes",
            _ => false,
        };
    }

    /// <summary>A list field that some panels send as an array and others as a comma string.</summary>
    public static IReadOnlyList<string> StrList(this JsonElement e, string name)
    {
        var v = e.Prop(name);
        if (v is null) return Array.Empty<string>();
        var x = v.Value;
        if (x.ValueKind == JsonValueKind.Array)
            return x.EnumerateArray().Select(AsString).Where(s => !string.IsNullOrWhiteSpace(s)).Select(s => s!.Trim()).ToList();
        var str = AsString(x);
        if (string.IsNullOrWhiteSpace(str)) return Array.Empty<string>();
        return str.Split(',', StringSplitOptions.RemoveEmptyEntries | StringSplitOptions.TrimEntries);
    }

    /// <summary>
    /// <c>get_short_epg</c> and <c>get_simple_data_table</c> send titles and
    /// descriptions base64-encoded; some panels send them plain. Decode when it
    /// is valid base64 of valid UTF-8, otherwise keep the text as it came.
    /// </summary>
    public static string MaybeBase64(string s)
    {
        if (string.IsNullOrEmpty(s)) return s;
        var t = s.Trim();
        if (t.Length % 4 != 0) return s;
        foreach (var c in t)
        {
            if (!(char.IsAsciiLetterOrDigit(c) || c is '+' or '/' or '=')) return s;
        }
        try
        {
            var bytes = Convert.FromBase64String(t);
            var decoded = new UTF8Encoding(false, true).GetString(bytes);
            return decoded.Any(ch => char.IsControl(ch) && ch is not '\n' and not '\r' and not '\t') ? s : decoded;
        }
        catch (FormatException) { return s; }
        catch (DecoderFallbackException) { return s; }
    }
}
