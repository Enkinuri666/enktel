using System.Globalization;
using System.Text;

namespace EnkTel.Core.Util;

/// <summary>
/// Folds text for search so "cetvrtak" finds "Četvrtak" and "dorde" finds
/// "Đorđe". NFD alone strips č ć š ž but leaves đ and Đ, which are letters in
/// their own right in Unicode, so those are mapped by hand. Ex-Yu titles are
/// most of this catalogue, so this matters more than it would elsewhere.
/// </summary>
public static class TextFold
{
    public static string Fold(string? s)
    {
        if (string.IsNullOrEmpty(s)) return string.Empty;
        var nfd = s.Normalize(NormalizationForm.FormD);
        var sb = new StringBuilder(nfd.Length);
        foreach (var c in nfd)
        {
            var cat = CharUnicodeInfo.GetUnicodeCategory(c);
            if (cat == UnicodeCategory.NonSpacingMark) continue;
            switch (c)
            {
                case 'đ': case 'Đ': sb.Append('d'); break;
                case 'ł': case 'Ł': sb.Append('l'); break;
                case 'ß': sb.Append("ss"); break;
                case 'æ': case 'Æ': sb.Append("ae"); break;
                case 'ø': case 'Ø': sb.Append('o'); break;
                default:
                    if (char.IsLetterOrDigit(c)) sb.Append(char.ToLowerInvariant(c));
                    else sb.Append(' ');
                    break;
            }
        }
        // Collapse runs of separators.
        var parts = sb.ToString().Split(' ', StringSplitOptions.RemoveEmptyEntries);
        return string.Join(' ', parts);
    }

    public static string[] Tokens(string? s) =>
        Fold(s).Split(' ', StringSplitOptions.RemoveEmptyEntries);
}
