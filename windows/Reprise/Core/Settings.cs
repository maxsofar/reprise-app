using System.Text.Json;
using System.Text.Json.Nodes;

namespace Reprise.Core;

/// <summary>Settings in one JSON file in the user's own profile folder (a folder of this app's own: the Compose app has its own).</summary>
public sealed class Settings
{
    public static readonly string AppDir = Directory.CreateDirectory(Path.Combine(
        Environment.GetEnvironmentVariable("APPDATA") ?? Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "RepriseNative")).FullName;

    private readonly string file = Path.Combine(AppDir, "settings.json");
    private readonly Dictionary<string, string> values = new();
    private readonly object gate = new();

    public Settings()
    {
        try
        {
            foreach (var (k, v) in JsonNode.Parse(File.ReadAllText(file))!.AsObject()) values[k] = v?.ToString() ?? "";
        }
        catch { }
    }

    public string this[string key]
    {
        get { lock (gate) return values.GetValueOrDefault(key, ""); }
        set
        {
            lock (gate)
            {
                values[key] = value;
                var o = new JsonObject();
                foreach (var (k, v) in values) o[k] = v;
                ProgressRepository.WriteAtomically(file, o.ToJsonString(new JsonSerializerOptions { WriteIndented = true }));
            }
        }
    }

    public string DeviceID
    {
        get
        {
            var id = this["deviceID"];
            if (id.Length == 0) this["deviceID"] = id = Guid.NewGuid().ToString().ToUpperInvariant();
            return id;
        }
    }

    public string DeviceName { get; } = Environment.GetEnvironmentVariable("COMPUTERNAME") ?? Environment.MachineName;
}
