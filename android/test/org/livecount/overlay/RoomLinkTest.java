package org.livecount.overlay;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Synthetic tests only. No system clipboard, live rooms or network I/O. */
public final class RoomLinkTest {
    private static final String SHORT = "https://v.douyin.com/Fake_A-1/";
    private static final String WEB = "https://live.douyin.com/00123";
    private static final String SESSION = "0000000000000000001";
    private static final String SHARE = "https://webcast.amemv.com/douyin/webcast/reflow/" + SESSION;
    private static final String BINDING = "{\"roomId\":\"" + SESSION + "\",\"web_rid\":\"00123\"}";
    private static int passed;

    private static void check(String text, String expected, String[] requests, String... responses) {
        List<String> visited = new ArrayList<>();
        String actual = null;
        try {
            actual = RoomLink.resolve(text, (url, landing, deadline) -> {
                int index = visited.size();
                visited.add(url.toString());
                if (index >= responses.length) throw new AssertionError("unexpected request");
                String s = responses[index];
                if (s.equals("FAIL")) throw new IOException("fixture-private-info");
                if (s.startsWith("<")) return new RoomLink.Reply(null, s);
                return new RoomLink.Reply(s, null);
            });
        } catch (IOException error) {
            if (error.getMessage() == null || error.getMessage().contains("fixture-private-info")) {
                throw new AssertionError("unsafe error");
            }
        }
        if (!(expected == null ? actual == null : expected.equals(actual))
                || !visited.equals(Arrays.asList(requests))) {
            throw new AssertionError("fixture " + (passed + 1) + " expected " + expected + ", got " + actual);
        }
        passed++;
    }

    public static void main(String[] args) {
        String[] none = {}, one = {SHORT}, two = {SHORT, SHARE};
        check("00123", "00123", none);
        check("直播间：" + WEB + "?anything=fixture-private-info#extra。", "00123", none);
        check("www.douyin.com/follow/live/00123/", "00123", none);
        check("https://www.douyin.com/live/00123", "00123", none);
        check("https://live.douyin.com:443/00123/", "00123", none);
        check(null, null, none);
        check(" ", null, none);
        check(SESSION, null, none);
        check("https://live.douyin.com/" + SESSION, null, none);
        check("http://live.douyin.com/00123", null, none);
        check("https://live.douyin.com.invalid/00123", null, none);
        check("https://user@v.douyin.com/share/", null, none);
        check("https://v.douyin.com:444/share/", null, none);
        check("https://v.douyin.com/x%2Fy", null, none);
        check("https://www.douyin.com/video/00123", null, none);
        check("https://example.invalid/?next=" + SHORT, null, none);
        check(WEB + " " + SHORT, null, none);
        check("来自抖音 " + SHORT + "?extra=fixture-private-info 分享", "00123", one, WEB);
        check(SHORT, "00123", one, "//live.douyin.com/00123");
        check(SHORT, null, one, "https://example.invalid/redirect");
        check(SHORT, null, one, "http://live.douyin.com/00123");
        check(SHORT, null, one, "/Fake_A-1/");
        check(SHORT, null, one, "FAIL");
        check(SHORT, null, one, "https://v.douyin.com/../x");
        check(SHORT, null, one, "<script>" + BINDING + "</script>");
        check(SHORT, "00123", two, SHARE + "?web_rid=555", "<script>" + BINDING + "</script>");
        check(SHORT, "00123", two, SHARE, "<script>self.__pace_f.push([1,\""
                + BINDING.replace("\"", "\\\"") + "\"])</script>");
        check(SHORT, null, two, SHARE, "<script>" + BINDING.replace(SESSION, "123") + "</script>");
        check(SHORT, null, two, SHARE, "<script>[" + BINDING + ","
                + BINDING.replace("00123", "00234") + "]</script>");
        check(SHORT, null, two, SHARE, "<script>{\"room_id\":\"" + SESSION
                + "\",\"recommended\":{\"web_rid\":123}}</script>");
        check(SHORT, null, two, SHARE, "<script>{\"text\":\""
                + BINDING.replace("\"", "\\\"") + "\"}</script>");
        check(SHORT, null, two, SHARE, "<script>{\"room_id\":\"" + SESSION + "\"}</script>");
        check(SHORT, null, two, SHARE, SHARE.replace(SESSION, "0000000000000000002"));
        String landing = "<script>self.__rsc_f.push([1,\"a:[{\\\"data\\\":{\\\"room\\\":{\\\"idStr\\\":\\\""
                + SESSION + "\\\",\\\"owner\\\":{\\\"webRid\\\":\\\"00123\\\"}}}}]\"])</script>";
        check(SHORT, "00123", two, SHARE, landing);
        check(SHORT, null, two, SHARE, landing.replace(SESSION, "0000000000000000003"));
        check(SHORT, null, two, SHARE, landing.replace("owner", "recommendation"));
        System.out.println("OK: " + passed + " offline room link cases");
    }
}
