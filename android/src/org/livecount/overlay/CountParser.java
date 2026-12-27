package org.livecount.overlay;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Reads an already downloaded page. No networking, JavaScript execution or logging. */
public final class CountParser {
    private CountParser() {}

    public static final class Result {
        public final long count;
        public final String nickname;
        public final String error;

        private Result(long count, String nickname, String error) {
            this.count = count;
            this.nickname = nickname;
            this.error = error;
        }

        public boolean ok() { return count > 0 && error.isEmpty(); }
    }

    private static final int MAX_HTML = 6_000_000;
    private static final Pattern RID = Pattern.compile("[0-9]{1,24}");
    private static final Pattern SCRIPT = Pattern.compile("(?i)<script\\b[^>]*>");
    private static final Pattern END_SCRIPT = Pattern.compile("(?i)</script\\s*>");
    private static final Pattern PUSH = Pattern.compile(
            "\\b__(?:pace|rsc)_f\\s*\\.\\s*push\\s*\\(\\s*\\[\\s*1\\s*,\\s*(?=\")");
    private static final Pattern SHARED_ROOM = Pattern.compile(
            "[{,]\\s*\"data\"\\s*:\\s*\\{\\s*\"room\"\\s*:\\s*(?=\\{)");

    // Mobile share pages bind the session to the owner's web room.
    // Use the exact string ID. A mobile page's numeric ID may be rounded.
    static String sharedRoom(String html, String session) {
        if (session == null || html == null || html.length() > MAX_HTML) return null;
        try {
            String stream = readStream(html);
            Matcher m = SHARED_ROOM.matcher(stream);
            Cursor json = new Cursor(stream);
            String result = null;
            while (m.find(json.pos)) {
                json.pos = m.end();
                Object room = json.value(0);
                if (!session.equals(text(room, "idStr"))) continue;
                String web = text(get(room, "owner"), "webRid");
                if (!web.matches("[0-9]{1,18}") || (result != null && !web.equals(result))) return null;
                result = web;
            }
            return result;
        } catch (IllegalArgumentException badData) { return null; }
    }
    private static final Pattern STORE = Pattern.compile("[{,]\\s*\"roomStore\"\\s*:\\s*(?=\\{)");
    private static final Pattern ONLINE = Pattern.compile(
            "[0-9.,万亿wWkK人+＋\\s]{0,48}(?:在线观众|在线人数|人在线|在线)");
    private static final Pattern TEN_WAN = Pattern.compile("10(?:万|[wW])[+＋]");
    private static final Pattern INTEGER = Pattern.compile("[0-9]{1,19}");
    private static final Pattern NUMBER = Pattern.compile(
            "-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");

    private static Result fail(String reason) { return new Result(0, "", reason); }

    public static Result parse(String html, String webRid) {
        if (webRid == null || !RID.matcher(webRid).matches()) return fail("直播间链接无效");
        if (html == null || html.isEmpty() || html.length() > MAX_HTML) return fail("直播页未提供人数");
        try {
            String stream = readStream(html);
            if (stream.isEmpty()) return fail("直播页未提供人数");
            Matcher store = STORE.matcher(stream);
            Cursor json = new Cursor(stream);
            while (store.find(json.pos)) {
                json.pos = store.end();
                Object root = json.value(0);
                Object info = get(root, "roomInfo");
                if (!webRid.equals(text(info, "web_rid"))) continue;
                Object room = get(info, "room");
                if (!(room instanceof Map)) continue;
                String expected = text(info, "roomId");
                String actual = text(room, "id_str");
                if (!expected.isEmpty() && !actual.isEmpty() && !expected.equals(actual)) continue;
                if (!"2".equals(text(room, "status"))) return fail("直播间未开播或已结束");
                Object stats = get(room, "room_view_stats");
                Object hidden = get(stats, "is_hidden");
                if (Boolean.TRUE.equals(hidden)) return fail("直播间已隐藏人数");
                String label = text(stats, "display_long").trim();
                if (!Boolean.FALSE.equals(hidden) || !"1".equals(text(stats, "display_type"))
                        || (has(stats, "incremental") && !Boolean.FALSE.equals(get(stats, "incremental")))
                        || !ONLINE.matcher(label).matches()) return fail("未提供在线人数");
                String digits = text(stats, "display_value");
                if (!INTEGER.matcher(digits).matches()) return fail("未提供具体在线人数");
                long n = Long.parseLong(digits);
                if (n <= 0 || (n < 100_000 && TEN_WAN.matcher(label).lookingAt())) {
                    return fail("未提供具体在线人数");
                }
                String nick = text(get(info, "anchor"), "nickname").replaceAll("[\\p{Cc}\\p{Cf}]", "").trim();
                if (nick.codePointCount(0, nick.length()) > 32) {
                    nick = nick.substring(0, nick.offsetByCodePoints(0, 31)) + "…";
                }
                return new Result(n, nick, "");
            }
            return fail("未找到对应直播间");
        } catch (IllegalArgumentException e) {
            // Never surface raw HTML, URLs, user text or exception details.
            return fail("直播页数据不完整");
        }
    }

    private static boolean has(Object obj, String key) {
        return obj instanceof Map && ((Map<?, ?>) obj).containsKey(key);
    }

    private static Object get(Object obj, String key) {
        return obj instanceof Map ? ((Map<?, ?>) obj).get(key) : null;
    }

    private static String text(Object obj, String key) {
        Object value = get(obj, key);
        return value instanceof String ? (String) value : "";
    }

    // A chunk may end inside a nested JSON string. Decode the outer quoting
    // once per chunk before joining, keeping the embedded JSON intact.
    private static String readStream(String html) {
        Matcher open = SCRIPT.matcher(html);
        Matcher close = END_SCRIPT.matcher(html);
        Matcher push = PUSH.matcher(html);
        Cursor page = new Cursor(html);
        StringBuilder stream = new StringBuilder();
        int next = 0;
        while (open.find(next)) {
            if (!close.find(open.end())) break;
            next = close.end();
            page.pos = open.end();
            page.limit = close.start();
            while (push.region(page.pos, page.limit).find()) {
                page.pos = push.end();
                page.string(stream);
            }
        }
        return stream.toString();
    }

    // Strict, bounded JSON reader shared by Android and plain-JDK tests.
    // Only roomStore objects are parsed. Arrays are skipped, and numeric
    // lexemes stay as strings so decimal IDs never pass through a double.
    private static final class Cursor {
        final String s;
        int pos, limit, nodes;

        Cursor(String s) { this.s = s; limit = s.length(); }

        private boolean eat(char c) {
            if (pos >= limit || s.charAt(pos) != c) return false;
            pos++;
            return true;
        }

        private void require(char c) {
            if (!eat(c)) throw new IllegalArgumentException();
        }

        private void space() {
            while (pos < limit) {
                char c = s.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\r' && c != '\n') return;
                pos++;
            }
        }

        void string(StringBuilder out) {
            require('"');
            while (pos < limit) {
                char c = s.charAt(pos++);
                if (c == '"') return;
                if (c < 32) throw new IllegalArgumentException();
                if (c != '\\') { out.append(c); continue; }
                if (pos == limit) throw new IllegalArgumentException();
                c = s.charAt(pos++);
                switch (c) {
                    case '"': case '\\': case '/': out.append(c); break;
                    case 'b': out.append('\b'); break;
                    case 'f': out.append('\f'); break;
                    case 'n': out.append('\n'); break;
                    case 'r': out.append('\r'); break;
                    case 't': out.append('\t'); break;
                    case 'u':
                        if (limit - pos < 4) throw new IllegalArgumentException();
                        int code = 0;
                        for (int i = 0; i < 4; i++) {
                            char digit = s.charAt(pos++);
                            int value = Character.digit(digit, 16);
                            if (digit > 127 || value < 0) throw new IllegalArgumentException();
                            code = code * 16 + value;
                        }
                        out.append((char) code);
                        break;
                    default: throw new IllegalArgumentException();
                }
            }
            throw new IllegalArgumentException();
        }

        private String string() {
            StringBuilder out = new StringBuilder();
            string(out);
            return out.toString();
        }

        Object value(int depth) {
            space();
            if (pos >= limit || depth > 64 || ++nodes > 100_000) throw new IllegalArgumentException();
            if (s.charAt(pos) == '"') return string();
            if (eat('{')) {
                Map<String, Object> obj = new HashMap<>();
                space();
                if (eat('}')) return obj;
                do {
                    space();
                    String key = string();
                    if (obj.containsKey(key)) throw new IllegalArgumentException();
                    space();
                    require(':');
                    obj.put(key, value(depth + 1));
                    space();
                } while (eat(','));
                require('}');
                return obj;
            }
            if (eat('[')) {
                space();
                if (eat(']')) return null;
                do { value(depth + 1); space(); } while (eat(','));
                require(']');
                return null;
            }
            if (s.startsWith("true", pos)) { pos += 4; return Boolean.TRUE; }
            if (s.startsWith("false", pos)) { pos += 5; return Boolean.FALSE; }
            if (s.startsWith("null", pos)) { pos += 4; return null; }
            Matcher num = NUMBER.matcher(s).region(pos, limit);
            if (!num.lookingAt()) throw new IllegalArgumentException();
            pos = num.end();
            return num.group();
        }
    }
}
