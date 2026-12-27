package org.livecount.overlay;

/** Offline checks. All page fragments and identifiers are synthetic. */
public final class CountParserTest {
    private static final String RID = "00123";
    private static final String NICK = "示例主播";
    private static final String STATS = "{\"is_hidden\":false,\"display_short\":\"10万+\","
            + "\"display_long\":\"10万+在线观众\",\"display_value\":123456,"
            + "\"incremental\":false,\"display_type\":1}";
    private static int checks;

    private static String quote(String s) {
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n") + "\"";
    }

    private static String page(String s) {
        return "<script nonce=\"fixture\">self.__pace_f.push([1," + quote(s) + "])</script>";
    }

    private static String record(String stats) {
        String title = "{\"roomStore\":{\"roomInfo\":{\"title\":\"\\\\}}]\"}}}" + new String(new char[30000]).replace('\0', 'x');
        return "d:[\"$\",null,{\"state\":{\"roomStore\":{\"roomInfo\":{\"room\":{"
                + "\"id_str\":\"test-session\",\"status\":2,\"title\":" + quote(title)
                + ",\"metadata\":[null,true,false,-1.23e+2,{\"other\":17}],"
                + "\"user_count_str\":\"12w+\",\"stream_url\":" + quote("{\"b\":\"{\\\"k\\\":3}\"}")
                + ",\"other\":{\"room_view_stats\":{\"display_value\":42}},\"room_view_stats\":" + stats
                + "},\"roomId\":\"test-session\",\"web_rid\":\"" + RID
                + "\",\"anchor\":{\"nickname\":\"" + NICK + "\"}}}}}]\n";
    }

    private static void check(String label, String html, String id, long expected) {
        CountParser.Result result = CountParser.parse(html, id);
        if (result.count != expected || result.ok() != (expected > 0)
                || (result.ok() ? !NICK.equals(result.nickname) || !result.error.isEmpty()
                                : !result.nickname.isEmpty() || result.error.isEmpty())) {
            throw new AssertionError(label);
        }
        checks++;
    }

    private static void check(String label, String html, long expected) {
        check(label, html, RID, expected);
    }

    private static void stats(String label, String stats, long expected) {
        check(label, page(record(stats)), expected);
    }

    public static void main(String[] args) {
        String data = record(STATS);
        String wrong = data.replace(RID, "999").replace("123456", "765432");
        check("normal", page(data), 123456);
        check("wrong then matching", page("{\"roomStore\":{}}") + page(wrong) + page(data), 123456);
        check("split field", page(data.substring(0, 25)) + page(data.substring(25)), 123456);
        int cut = data.indexOf("\\\"roomStore") + 1;
        check("split backslash", page(data.substring(0, cut)) + page(data.substring(cut)), 123456);
        check("multiple chunks", "<script>self.__pace_f.push([1," + quote(data.substring(0, 7))
                + "]);self.__pace_f.push([1," + quote(data.substring(7)) + "])</script>", 123456);
        check("escaped chunk", page(data).replace("示", "\\u793a"), 123456);
        check("escaped inner string", page(data.replace("示", "\\u793a")), 123456);
        check("nickname control", page(data.replace("示", "\\u0000示")), 123456);
        check("wrong room", page(wrong), 0);
        check("session mismatch", page(data.replace("\"roomId\":\"test-session\"", "\"roomId\":\"other\"")), 0);
        check("fake embedded JSON", page(quote(data)), 0);
        check("outside script", data, 0);
        check("ended", page(data.replace("\"status\":2", "\"status\":4")), 0);
        check("empty", null, 0);
        check("invalid ID", page(data), "00123\n", 0);
        check("missing ID", page(data), null, 0);
        check("truncated", page(data.substring(0, 500)), 0);
        check("invalid outer escape", "<script>self.__pace_f.push([1,\"\\q\"])</script>", 0);
        check("invalid inner escape", page(data.replace(NICK, "\\q")), 0);
        check("duplicate key", page(data.replace("\"status\":2", "\"status\":2,\"status\":2")), 0);
        stats("cumulative", STATS.replace("10万+在线观众", "15万人看过"), 0);
        stats("wrong type", STATS.replace("type\":1", "type\":3"), 0);
        stats("incremental", STATS.replace("tal\":false", "tal\":true"), 0);
        stats("hidden", STATS.replace("den\":false", "den\":true"), 0);
        stats("hidden not boolean", STATS.replace("den\":false", "den\":\"false\""), 0);
        stats("missing stats", "null", 0);
        stats("rounded count", STATS.replace("123456", "\"10万+\""), 0);
        stats("inconsistent label", STATS.replace("123456", "7654"), 0);
        stats("small count", STATS.replace("123456", "7432").replace("10万+", "7432"), 7432);
        stats("numeric string", STATS.replace("123456", "\"120001\""), 120001);
        stats("ignore total", STATS.replace("123456", "123456,\"total_user\":2000000"), 123456);
        stats("not integer", STATS.replace("123456", "123456.5"), 0);
        stats("overflow", STATS.replace("123456", "9999999999999999999"), 0);
        stats("negative", STATS.replace("123456", "-123456"), 0);
        stats("zero", STATS.replace("123456", "0"), 0);
        System.out.println("CountParser: " + checks + " offline tests passed");
    }
}
