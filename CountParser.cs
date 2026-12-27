using System;
using System.Collections.Generic;
using System.Globalization;
using System.Text;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;

// Read only the public room's initial page snapshot. Never infer a count
// from rounded strings, totals, or other rooms included on the same page.
internal static class CountParser
{
    private const int Limit = 32 * 1024 * 1024;
    private static readonly Regex Chunk = new Regex(
        @"__pace_f\s*\.\s*push\s*\(\s*\[\s*1\s*,\s*(?="")",
        RegexOptions.CultureInvariant);
    private static readonly Regex Store = new Regex(
        @"(?<=[{,])\s*""roomStore""\s*:\s*(?=\{)", RegexOptions.CultureInvariant);
    private static readonly Regex Online = new Regex(
        @"^[\d.,万亿wWkK人+＋\s]*(?:在线观众|在线人数|人在线|在线)$",
        RegexOptions.CultureInvariant);

    private static int EndString(string s, int start, int end)
    {
        for (int i = start + 1; i < end; i++)
        {
            if (s[i] == '\\') i++;
            else if (s[i] == '"') return i + 1;
        }
        return -1;
    }

    // Each __pace_f.push([1, "..."]) is one escaped string, which may end
    // mid-record. Decode each part once before joining. Inner JSON strings
    // (stream metadata, titles, chatter) then keep their own escaping.
    private static string ReadStream(string html, JavaScriptSerializer json)
    {
        var stream = new StringBuilder();
        int p = 0;
        while ((p = html.IndexOf("<script", p, StringComparison.OrdinalIgnoreCase)) >= 0)
        {
            int begin = html.IndexOf('>', p + 7);
            if (begin < 0) break;
            int end = html.IndexOf("</script", ++begin, StringComparison.OrdinalIgnoreCase);
            if (end < 0) break;
            p = end + 8;
            while (begin < end)
            {
                Match m = Chunk.Match(html, begin, end - begin);
                if (!m.Success) break;
                int start = m.Index + m.Length;
                begin = EndString(html, start, end);
                if (begin < 0) break;
                try { stream.Append(json.Deserialize<string>(html.Substring(start, begin - start))); }
                catch (ArgumentException) { stream.Append('\n'); }
                catch (InvalidOperationException) { stream.Append('\n'); }
            }
        }
        return stream.ToString();
    }

    private static int EndObject(string s, int start)
    {
        int level = 0;
        for (int i = start; i < s.Length; i++)
        {
            if (s[i] == '"')
            {
                int next = EndString(s, i, s.Length);
                if (next < 0) return -1;
                i = next - 1;
            }
            else if (s[i] == '{') level++;
            else if (s[i] == '}' && --level == 0) return i + 1;
        }
        return -1;
    }

    private static object Get(IDictionary<string, object> obj, string name)
    {
        object value;
        return obj != null && obj.TryGetValue(name, out value) ? value : null;
    }

    private static IDictionary<string, object> Child(IDictionary<string, object> obj, string name)
    {
        return Get(obj, name) as IDictionary<string, object>;
    }

    private static string Field(IDictionary<string, object> obj, string name)
    {
        var value = Get(obj, name);
        if (value is string || value is int || value is long)
            return Convert.ToString(value, CultureInfo.InvariantCulture);
        return "";
    }

    public static bool TryParse(string html, string webRid, out long count,
                                out string nickname, out string reason)
    {
        count = 0;
        nickname = "";
        reason = "直播间链接无效";
        if (string.IsNullOrEmpty(webRid) || !Regex.IsMatch(webRid, @"\A[0-9]{1,24}\z")) return false;
        reason = "直播页未提供人数";
        if (string.IsNullOrEmpty(html) || html.Length > Limit) return false;
        var json = new JavaScriptSerializer { MaxJsonLength = Limit, RecursionLimit = 128 };
        string stream = ReadStream(html, json);
        if (stream.Length == 0) return false;
        reason = "未找到对应直播间";
        for (int offset = 0; offset < stream.Length; )
        {
            Match m = Store.Match(stream, offset);
            if (!m.Success) break;
            int start = m.Index + m.Length;
            int end = EndObject(stream, start);
            if (end < 0) break;
            offset = end;
            IDictionary<string, object> store;
            try { store = json.DeserializeObject(stream.Substring(start, end - start)) as IDictionary<string, object>; }
            catch (ArgumentException) { continue; }
            catch (InvalidOperationException) { continue; }
            catch (FormatException) { continue; }
            catch (OverflowException) { continue; }
            var info = Child(store, "roomInfo");
            if (Field(info, "web_rid") != webRid) continue;
            var room = Child(info, "room");
            if (room == null) continue;
            string roomId = Field(info, "roomId");
            string id = Field(room, "id_str");
            if (roomId.Length > 0 && id.Length > 0 && roomId != id) continue;
            if (Field(room, "status") != "2")
            {
                reason = "直播间未开播或已结束";
                return false;
            }
            var stats = Child(room, "room_view_stats");
            reason = "未提供在线人数";
            if (stats == null) return false;
            if (object.Equals(Get(stats, "is_hidden"), true))
            {
                reason = "直播间已隐藏人数";
                return false;
            }
            if (!object.Equals(Get(stats, "is_hidden"), false) ||
                Field(stats, "display_type") != "1" ||
                object.Equals(Get(stats, "incremental"), true) ||
                !Online.IsMatch(Field(stats, "display_long").Trim())) return false;

            long n;
            reason = "未提供具体在线人数";
            if (!long.TryParse(Field(stats, "display_value"), NumberStyles.None,
                               CultureInfo.InvariantCulture, out n) || n <= 0) return false;
            if (n < 100000 && Regex.IsMatch(Field(stats, "display_long"), @"^\s*10(?:万|[wW])[+＋]"))
                return false;
            nickname = Field(Child(info, "anchor"), "nickname").Trim();
            count = n;
            reason = "";
            return true;
        }
        return false;
    }
}
