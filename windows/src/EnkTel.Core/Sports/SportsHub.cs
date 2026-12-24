using System.Text.RegularExpressions;
using EnkTel.Core.Epg;
using EnkTel.Core.Util;
using EnkTel.Core.Xtream;

namespace EnkTel.Core.Sports;

public enum Sport { Football, Basketball, Tennis, Handball, Water_Polo, Motorsport, Fighting, Other }

public sealed record SportsEvent(LiveChannel Channel, Programme Programme, Sport Sport, bool IsLive, bool LooksLikeMatch);

/// <summary>
/// The sports hub's view of the line: which channels carry sport, and what is
/// on them now and next, taken from the TV guide.
///
/// A channel counts as sport when its category or name says so in English or
/// in the Ex-Yu languages, or names a known sports broadcaster. A programme
/// "looks like a match" when its title has two sides ("Dinamo - Hajduk",
/// "Partizan vs Zvezda") or says live ("Uživo", "Live", "Direktno").
/// </summary>
public static class SportsHub
{
    private static readonly string[] SportWords =
    {
        "sport", "sports", "arena sport", "sport klub", "sportklub", "eurosport", "bein", "dazn", "espn",
        "sky sport", "tnt sport", "max sport", "nova sport", "supersport", "premier sport", "ligue",
        "football", "fudbal", "nogomet", "nba", "nfl", "nhl", "ufc", "f1", "formula", "tenis", "tennis",
        "kosarka", "rukomet", "match", "golf", "fight", "boxing", "boks", "mma", "laliga",
        "serie a", "bundesliga", "ppv", "hnl", "superliga", "euroleague", "abc liga",
    };

    private static readonly Regex Versus = new(@"\S\s+(?:-|–|vs\.?|v\.?)\s+\S", RegexOptions.IgnoreCase | RegexOptions.Compiled);
    private static readonly string[] LiveWords = { "uzivo", "live", "direktno", "prijenos", "prenos", "uzivo:" };

    public static bool IsSportsChannel(LiveChannel ch, string categoryName)
    {
        var hay = " " + TextFold.Fold(categoryName) + " " + TextFold.Fold(ch.Name) + " ";
        foreach (var w in SportWords)
        {
            var f = TextFold.Fold(w);
            // Short words need whole-word matches, or "f1" fires inside "hrt f1lm".
            if (f.Length <= 3 ? hay.Contains(" " + f + " ") : hay.Contains(f)) return true;
        }
        return false;
    }

    public static Sport Classify(string title, string channelName)
    {
        var t = " " + TextFold.Fold(title + " " + channelName) + " ";
        if (Has(t, "nba", "kosarka", "basket", "euroleague", "aba liga", "abaliga")) return Sport.Basketball;
        if (Has(t, "tenis", "tennis", "atp", "wta", "wimbledon", "roland garros")) return Sport.Tennis;
        if (Has(t, "rukomet", "handball", "ehf")) return Sport.Handball;
        if (Has(t, "vaterpolo", "water polo")) return Sport.Water_Polo;
        if (Has(t, "f1", "formula", "motogp", "moto gp", "nascar", "rally", "reli")) return Sport.Motorsport;
        if (Has(t, "ufc", "mma", "boxing", "boks", "fight", "kickbox", "glory", "oktagon")) return Sport.Fighting;
        if (Has(t, "football", "fudbal", "nogomet", "premier league", "champions league", "liga prvaka", "hnl", "superliga", "laliga", "la liga", "serie a", "bundesliga", "ligue 1", "uefa", "fifa", "europa league", "conference league")) return Sport.Football;
        return Sport.Other;
    }

    public static bool LooksLikeMatch(string title)
    {
        if (string.IsNullOrWhiteSpace(title)) return false;
        if (Versus.IsMatch(title)) return true;
        var f = " " + TextFold.Fold(title) + " ";
        return LiveWords.Any(w => f.Contains(" " + w.TrimEnd(':') + " "));
    }

    /// <summary>
    /// Builds Live now and Coming up lists from guide rows already fetched for
    /// the sports channels. Live matches first, then anything else live, then
    /// upcoming matches in start order.
    /// </summary>
    public static (List<SportsEvent> LiveNow, List<SportsEvent> Upcoming) Build(
        IEnumerable<(LiveChannel Channel, IReadOnlyList<Programme> Rows)> guide,
        DateTimeOffset now,
        TimeSpan horizon)
    {
        var live = new List<SportsEvent>();
        var upcoming = new List<SportsEvent>();
        foreach (var (ch, rows) in guide)
        {
            foreach (var p in rows)
            {
                if (p.End <= now) continue;
                if (p.Start > now + horizon) break;
                var match = LooksLikeMatch(p.Title);
                var ev = new SportsEvent(ch, p, Classify(p.Title, ch.Name), p.IsOn(now), match);
                if (ev.IsLive) live.Add(ev);
                else if (match) upcoming.Add(ev);
            }
        }
        live = live.OrderByDescending(e => e.LooksLikeMatch).ThenBy(e => e.Channel.Number).ToList();
        upcoming = upcoming.OrderBy(e => e.Programme.Start).ThenBy(e => e.Channel.Number).ToList();
        return (live, upcoming);
    }

    private static bool Has(string folded, params string[] words) =>
        words.Any(w => { var f = TextFold.Fold(w); return f.Length <= 3 ? folded.Contains(" " + f + " ") : folded.Contains(f); });
}
