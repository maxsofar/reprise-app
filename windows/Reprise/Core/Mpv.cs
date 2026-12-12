using System.Diagnostics;
using System.Globalization;
using System.Text;

namespace Reprise.Core;

public readonly record struct Position(double Seconds, double Duration);

/// <summary>Playback is mpv's: it plays about anything (MKV, DTS, TrueHD, picture subtitles) in its own window.</summary>
public static class Mpv
{
    private const string Script = """
-- Tells Reprise where playback is: "position duration" in the file named by REPRISE_STATUS.
local status = os.getenv("REPRISE_STATUS")

local function write()
    local position = mp.get_property_number("time-pos")
    local duration = mp.get_property_number("duration")
    if not status or not position or not duration then return end
    local file = io.open(status, "w")
    if file then
        file:write(string.format("%.2f %.2f", position, duration))
        file:close()
    end
end

mp.add_periodic_timer(2, write)
mp.register_event("playback-restart", write)
mp.add_hook("on_unload", 50, write)
""";

    private static readonly string StatusFile = Path.Combine(Settings.AppDir, "position.txt");
    private static readonly string ScriptFile = Path.Combine(Settings.AppDir, "reprise.lua");
    public static readonly string LogFile = Path.Combine(Settings.AppDir, "mpv.log");

    /// <summary>The mpv to run: the one set in Settings, else one found where it is usually installed.</summary>
    public static string? Find(string chosen)
    {
        var local = Environment.GetEnvironmentVariable("LOCALAPPDATA");
        var programs = Environment.GetEnvironmentVariable("ProgramFiles");
        var home = Environment.GetFolderPath(Environment.SpecialFolder.UserProfile);
        var usual = new[]
        {
            AppContext.BaseDirectory,
            programs is null ? null : Path.Combine(programs, "mpv"),
            programs is null ? null : Path.Combine(programs, "MPV Player"),
            local is null ? null : Path.Combine(local, "Programs", "mpv"),
            local is null ? null : Path.Combine(local, "Microsoft", "WinGet", "Links"),
            Path.Combine(home, "scoop", "shims"),
            @"C:\mpv",
        };
        var path = (Environment.GetEnvironmentVariable("PATH") ?? "").Split(Path.PathSeparator, StringSplitOptions.RemoveEmptyEntries);
        var candidates = new List<string>();
        if (!string.IsNullOrWhiteSpace(chosen)) candidates.Add(chosen.Trim().Trim('"'));
        candidates.AddRange(path.Concat(usual.Where(u => u != null).Select(u => u!)).Select(d => Path.Combine(d, "mpv.exe")));
        return candidates.FirstOrDefault(c => { try { return File.Exists(c) && Path.GetFileName(c).StartsWith("mpv", StringComparison.OrdinalIgnoreCase); } catch { return false; } });
    }

    public static Process Start(string mpv, string url, string title, double? from, IReadOnlyDictionary<string, string> headers,
        string audioLanguage, string subtitleLanguage)
    {
        try { File.Delete(StatusFile); } catch { }
        File.WriteAllText(ScriptFile, Script);
        var psi = new ProcessStartInfo(mpv) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, RedirectStandardError = true };
        psi.Environment["REPRISE_STATUS"] = StatusFile;
        var args = psi.ArgumentList;
        args.Add("--force-window=immediate");
        args.Add($"--force-media-title={title}");
        args.Add($"--script={ScriptFile}");
        // Torrents arrive unevenly: read well ahead.
        args.Add("--cache=yes");
        args.Add("--demuxer-max-bytes=512MiB");
        args.Add("--network-timeout=90");
        if (from is { } f) args.Add($"--start=+{(long)f}");
        foreach (var (k, v) in headers) args.Add($"--http-header-fields-append={k}: {v}");
        if (audioLanguage.Length > 0) args.Add($"--alang={audioLanguage}");
        if (subtitleLanguage.Length > 0) args.Add($"--slang={subtitleLanguage}");
        args.Add(url);
        var p = Process.Start(psi)!;
        var log = new StreamWriter(LogFile, false, Encoding.UTF8) { AutoFlush = true };
        void Pipe(StreamReader r) => Task.Run(async () => { string? l; while ((l = await r.ReadLineAsync()) != null) lock (log) log.WriteLine(l); });
        Pipe(p.StandardOutput);
        Pipe(p.StandardError);
        return p;
    }

    public static Position? ReadPosition()
    {
        try
        {
            var parts = File.ReadAllText(StatusFile).Trim().Split(' ');
            return new Position(double.Parse(parts[0], CultureInfo.InvariantCulture), double.Parse(parts[1], CultureInfo.InvariantCulture));
        }
        catch { return null; }
    }
}
