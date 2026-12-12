using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;

namespace Reprise.Core;

/// <summary>Finds TorrServer on the local network: asks every address in the subnet (at most a /24) on the default port.</summary>
public static class ServerDiscovery
{
    public const int TorrServerPort = 8090;

    public static async Task Scan(Action<string> found, CancellationToken ct = default)
    {
        using var gate = new SemaphoreSlim(64);
        using var http = new HttpClient(new SocketsHttpHandler { ConnectTimeout = TimeSpan.FromMilliseconds(1200) }) { Timeout = TimeSpan.FromMilliseconds(1800) };
        var tasks = CandidateHosts().Select(async host =>
        {
            await gate.WaitAsync(ct);
            try
            {
                var body = await http.GetStringAsync($"http://{host}:{TorrServerPort}/echo", ct);
                if (ParseEcho(body) != null) found($"{host}:{TorrServerPort}");
            }
            catch { }
            finally { gate.Release(); }
        }).ToList();
        try { await Task.WhenAll(tasks); } catch (OperationCanceledException) { }
    }

    public const int SyncPort = 8095;

    /// <summary>Finds the sync service the same way: its /v1/health answers {"ok": true, "seq": N}.</summary>
    public static async Task ScanSync(Action<string> found, CancellationToken ct = default)
    {
        using var gate = new SemaphoreSlim(64);
        using var http = new HttpClient(new SocketsHttpHandler { ConnectTimeout = TimeSpan.FromMilliseconds(1200) }) { Timeout = TimeSpan.FromMilliseconds(1800) };
        var tasks = CandidateHosts().Select(async host =>
        {
            await gate.WaitAsync(ct);
            try
            {
                var body = await http.GetStringAsync($"http://{host}:{SyncPort}/v1/health", ct);
                if (IsSyncHealth(body)) found($"{host}:{SyncPort}");
            }
            catch { }
            finally { gate.Release(); }
        }).ToList();
        try { await Task.WhenAll(tasks); } catch (OperationCanceledException) { }
    }

    public static bool IsSyncHealth(string body)
    {
        try { return System.Text.Json.Nodes.JsonNode.Parse(body) is System.Text.Json.Nodes.JsonObject o && o["ok"]?.GetValue<bool>() == true && o["seq"] is not null; }
        catch { return false; }
    }

    /// <summary>TorrServer's /echo answers with its bare version ("MatriX.152"); HTML or JSON is something else.</summary>
    public static string? ParseEcho(string body)
    {
        var text = (body.Length > 256 ? body[..256] : body).Trim();
        return text.Length is > 0 and <= 48 && !text.Contains('<') && !text.Contains('{') ? text : null;
    }

    public static List<string> CandidateHosts()
    {
        var result = new List<string>();
        foreach (var nic in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (nic.OperationalStatus != OperationalStatus.Up || nic.NetworkInterfaceType == NetworkInterfaceType.Loopback) continue;
            foreach (var ua in nic.GetIPProperties().UnicastAddresses)
            {
                if (ua.Address.AddressFamily != AddressFamily.InterNetwork) continue;
                var b = ua.Address.GetAddressBytes();
                var ip = (long)b[0] << 24 | (long)b[1] << 16 | (long)b[2] << 8 | b[3];
                result.AddRange(HostsNear(ip, ua.PrefixLength));
            }
        }
        return result.Distinct().ToList();
    }

    public static IEnumerable<string> HostsNear(long ip, int prefixLength)
    {
        if (!IsPrivate(ip) || prefixLength is < 0 or > 30) return Array.Empty<string>();
        var prefix = Math.Max(prefixLength, 24);
        var mask = (0xFFFFFFFFL << (32 - prefix)) & 0xFFFFFFFFL;
        var network = ip & mask;
        var broadcast = network | (~mask & 0xFFFFFFFFL);
        return Enumerable.Range(1, (int)(broadcast - network - 1)).Select(i => network + i).OrderBy(h => Math.Abs(h - ip)).Select(Fmt);
    }

    private static bool IsPrivate(long ip) =>
        (ip & 0xFF000000L) == 0x0A000000L || (ip & 0xFFF00000L) == 0xAC100000L || (ip & 0xFFFF0000L) == 0xC0A80000L;

    private static string Fmt(long ip) => $"{ip >> 24 & 0xFF}.{ip >> 16 & 0xFF}.{ip >> 8 & 0xFF}.{ip & 0xFF}";
}
