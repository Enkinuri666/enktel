using System.Text.Json;
using System.Text.Json.Serialization;

namespace EnkTel.Core.Library;

/// <summary>
/// Small JSON files on disk, written atomically (temp file then replace) so a
/// crash or power cut mid-save never leaves a half-written settings file that
/// would sign the subscriber out.
/// </summary>
public static class JsonStore
{
    public static readonly JsonSerializerOptions Options = new()
    {
        WriteIndented = false,
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        DefaultIgnoreCondition = JsonIgnoreCondition.WhenWritingNull,
        Converters = { new JsonStringEnumConverter() },
    };

    private static readonly SemaphoreSlim WriteGate = new(1);

    public static T? Load<T>(string path) where T : class
    {
        try
        {
            if (!File.Exists(path)) return null;
            using var fs = File.OpenRead(path);
            return JsonSerializer.Deserialize<T>(fs, Options);
        }
        catch (Exception e) when (e is JsonException or IOException or UnauthorizedAccessException)
        {
            return null;
        }
    }

    public static async Task<T?> LoadAsync<T>(string path, CancellationToken ct = default) where T : class
    {
        try
        {
            if (!File.Exists(path)) return null;
            await using var fs = new FileStream(path, FileMode.Open, FileAccess.Read, FileShare.Read, 1 << 16, true);
            return await JsonSerializer.DeserializeAsync<T>(fs, Options, ct).ConfigureAwait(false);
        }
        catch (Exception e) when (e is JsonException or IOException or UnauthorizedAccessException)
        {
            return null;
        }
    }

    public static async Task SaveAsync<T>(string path, T value, CancellationToken ct = default)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var tmp = path + ".tmp";
        await WriteGate.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            await using (var fs = new FileStream(tmp, FileMode.Create, FileAccess.Write, FileShare.None, 1 << 16, true))
            {
                await JsonSerializer.SerializeAsync(fs, value, Options, ct).ConfigureAwait(false);
            }
            File.Move(tmp, path, true);
        }
        finally { WriteGate.Release(); }
    }

    public static void Save<T>(string path, T value)
    {
        Directory.CreateDirectory(Path.GetDirectoryName(path)!);
        var tmp = path + ".tmp";
        WriteGate.Wait();
        try
        {
            using (var fs = new FileStream(tmp, FileMode.Create, FileAccess.Write, FileShare.None))
                JsonSerializer.Serialize(fs, value, Options);
            File.Move(tmp, path, true);
        }
        finally { WriteGate.Release(); }
    }
}
