using System.Text.RegularExpressions;

namespace Reprise.Core;

/// <summary>"Episode 2" before "Episode 10", like Finder's sort.</summary>
public static class Natural
{
    private static readonly Regex Pattern = new(@"\d+|\D+", RegexOptions.Compiled);

    private static List<string> Parts(string s) => Pattern.Matches(s.ToLowerInvariant()).Select(m => m.Value).ToList();

    public static List<T> Sorted<T>(IEnumerable<T> items, Func<T, string> name) =>
        items.Select(i => (i, p: Parts(name(i)))).OrderBy(x => x, Comparer<(T i, List<string> p)>.Create((x, y) => Compare(x.p, y.p))).Select(x => x.i).ToList();

    private static int Compare(List<string> pa, List<string> pb)
    {
        for (var i = 0; i < Math.Min(pa.Count, pb.Count); i++)
        {
            var x = pa[i]; var y = pb[i];
            int c;
            if (char.IsDigit(x[0]) && char.IsDigit(y[0]))
            {
                var tx = x.TrimStart('0'); var ty = y.TrimStart('0');
                c = tx.Length != ty.Length ? tx.Length.CompareTo(ty.Length) : string.CompareOrdinal(tx, ty);
            }
            else c = string.CompareOrdinal(x, y);
            if (c != 0) return c;
        }
        return pa.Count.CompareTo(pb.Count);
    }
}
