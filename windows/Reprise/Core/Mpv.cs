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

-- The app decides what a click does (pause, or drag the mini window): tell it about presses and releases.
mp.add_forced_key_binding("MBTN_LEFT", "reprise-click", function(e)
    if e.event == "down" then mp.commandv("script-message", "reprise-down")
    elseif e.event == "up" then mp.commandv("script-message", "reprise-up") end
end, {complex = true})
""";

    private const string InputConf = "f script-message reprise-fullscreen\nMBTN_LEFT_DBL script-message reprise-fullscreen\nESC script-message reprise-escape\n";
    private static readonly string InputFile = Path.Combine(Settings.AppDir, "input.conf");
    /// <summary>Night mode: quiet speech comes up and loud scenes go down.</summary>
    public const string NightFilter = "lavfi=[acompressor=threshold=0.06:ratio=5:attack=15:release=300:makeup=5]";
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
            Path.Combine(AppContext.BaseDirectory, "mpv"),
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
        string audioLanguage, string subtitleLanguage, IntPtr? wid = null, string? pipeName = null)
    {
        try { File.Delete(StatusFile); } catch { }
        WriteIfChanged(ScriptFile, Script);
        var psi = new ProcessStartInfo(mpv) { UseShellExecute = false, CreateNoWindow = true, RedirectStandardOutput = true, RedirectStandardError = true };
        psi.Environment["REPRISE_STATUS"] = StatusFile;
        var args = psi.ArgumentList;
        args.Add("--force-window=immediate");
        // 4K HEVC and HDR need the graphics card: hardware decoding, and the renderer that tone-maps HDR for an ordinary screen.
        args.Add("--hwdec=auto-safe");
        args.Add("--cursor-autohide=2000");
        args.Add("--vo=gpu-next");
        args.Add("--gpu-api=d3d11");
        if (wid is { } w)
        {
            // Playing inside the app: mpv draws into the app's video area, keeps its own controls, and our buttons talk to it over the pipe.
            WriteIfChanged(InputFile, InputConf);
            args.Add($"--wid={(long)w}");
            args.Add($"--input-conf={InputFile}");
            args.Add("--osc=yes");
        }
        if (pipeName != null) args.Add($@"--input-ipc-server=\\.\pipe\{pipeName}");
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
        var log = new StreamWriter(new FileStream(LogFile, FileMode.Create, FileAccess.Write, FileShare.ReadWrite | FileShare.Delete), Encoding.UTF8) { AutoFlush = true };
        p.EnableRaisingEvents = true;
        p.Exited += (_, _) => { Thread.Sleep(300); lock (log) log.Dispose(); };
        void PipeSafe(StreamReader r) => Task.Run(async () => { try { string? l; while ((l = await r.ReadLineAsync()) != null) lock (log) { try { log.WriteLine(l); } catch { } } } catch { } });
        PipeSafe(p.StandardOutput);
        PipeSafe(p.StandardError);
        return p;
    }

    /// <summary>The helper files are only rewritten when they changed, so a still-running mpv holding them never blocks a new start.</summary>
    private static void WriteIfChanged(string path, string text)
    {
        try { if (File.Exists(path) && File.ReadAllText(path) == text) return; File.WriteAllText(path, text); }
        catch (IOException) { }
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
