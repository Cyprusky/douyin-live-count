package org.livecount.overlay;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Resolve a user-supplied public room link once, before polling. Run off the UI thread. */
public final class RoomLink {
    private RoomLink() {}

    private static final String HELP = "请粘贴抖音直播间链接或输入网页版房间号";
    private static final String FALLBACK = "无法确认网页房间号，请粘贴 live.douyin.com 的直播间地址";
    private static final String NETWORK = "分享链接暂时无法打开，请稍后再试或使用网页版链接";
    private static final int MAX_TEXT = 8192, MAX_HTML = 2_000_000;
    private static final Pattern DIGITS = Pattern.compile("[0-9]{1,18}");
    private static final Pattern LINK = Pattern.compile("(?i)https?://[!-~]+");
    private static final Pattern SHORT = Pattern.compile("/[A-Za-z0-9_-]{1,100}/?");
    private static final Pattern LIVE = Pattern.compile("/([0-9]{1,18})/?");
    private static final Pattern WEB = Pattern.compile("/(?:[A-Za-z0-9_-]{1,64}/){0,4}live/([0-9]{1,18})/?");
    private static final Pattern REFLOW = Pattern.compile("/(?:douyin/)?webcast/reflow/([0-9]{19})/?");
    private static final Pattern SHARE = Pattern.compile("/share/live/([0-9]{19})/?");

    public static String resolve(String text) throws IOException {
        return resolve(text, RoomLink::request);
    }

    // Tests provide a local transport. Only reconstructed, query-free allowlisted URLs reach it.
    interface Transport { Reply get(URI uri, boolean landing, long deadline) throws IOException; }
    static final class Reply {
        final String location, html;
        Reply(String location, String html) { this.location = location; this.html = html; }
    }

    static String resolve(String text, Transport transport) throws IOException {
        if (text == null || text.length() > MAX_TEXT) throw new IOException(HELP);
        String value = text.trim();
        if (DIGITS.matcher(value).matches()) return value;
        if (value.matches("[0-9]{19,}")) throw new IOException(FALLBACK);
        if (value.matches("(?i)(?:live\\.|www\\.|v\\.)?douyin\\.com/.*")) value = "https://" + value;
        Matcher urls = LINK.matcher(value);
        Target target = null;
        while (urls.find()) {
            String candidate = urls.group().replaceFirst("[.,;:!?>)'\"\\]}]+$", "");
            Target next = parse(null, candidate);
            if (next == null) continue;
            if (target != null && !target.uri.equals(next.uri)) {
                throw new IOException("请一次只粘贴一个直播间链接");
            }
            target = next;
        }
        if (target == null) throw new IOException(HELP);
        long deadline = System.nanoTime() + 14_000_000_000L;
        Set<URI> visited = new HashSet<>();
        String session = null;
        while (target != null) {
            if (target.web != null) return target.web;
            if (visited.size() >= 4 || !visited.add(target.uri)) break;
            if (target.session != null) {
                if (session != null && !session.equals(target.session)) break;
                session = target.session;
            }
            Reply reply;
            try {
                reply = transport.get(target.uri, target.session != null, deadline);
            } catch (IOException | RuntimeException ignored) {
                throw new IOException(NETWORK);
            }
            if (reply.location == null) {
                if (target.session != null && reply.html != null) {
                    String rid = findWebId(reply.html, target.session);
                    if (rid != null) return rid;
                }
                break;
            }
            target = parse(target.uri, reply.location);
        }
        throw new IOException(FALLBACK);
    }

    private static final class Target {
        final URI uri;
        final String web, session;
        Target(String host, String path, String web, String session) {
            this.uri = URI.create("https://" + host + path);
            this.web = web;
            this.session = session;
        }
    }

    private static Target parse(URI base, String raw) {
        if (raw.length() > MAX_TEXT || raw.indexOf('\\') >= 0) return null;
        try {
            URI uri = new URI(raw);
            if (base != null) uri = base.resolve(uri);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || uri.getRawUserInfo() != null || (uri.getPort() != -1 && uri.getPort() != 443)) return null;
            String host = uri.getHost().toLowerCase(Locale.ROOT);
            String path = uri.getRawPath();
            if (path == null || path.length() > 320) return null;
            if (host.equals("v.douyin.com") && SHORT.matcher(path).matches()) {
                return new Target(host, path, null, null);
            }
            boolean www = host.equals("www.douyin.com") || host.equals("douyin.com");
            if (www || host.equals("live.douyin.com")) {
                Matcher m = (www ? WEB : LIVE).matcher(path);
                if (m.matches()) return new Target(host, path, m.group(1), null);
            }
            if (host.equals("webcast.amemv.com") || host.equals("webcast.douyin.com") || www) {
                Matcher m = (www ? SHARE : REFLOW).matcher(path);
                if (m.matches()) return new Target(host, path, null, m.group(1));
            }
        } catch (URISyntaxException | IllegalArgumentException ignored) { }
        return null;
    }

    private static int timeout(long deadline) throws IOException {
        long ms = (deadline - System.nanoTime()) / 1_000_000L;
        if (ms <= 0 || Thread.currentThread().isInterrupted()) throw new IOException();
        return (int) Math.min(4500L, ms);
    }

    private static Reply request(URI uri, boolean landing, long deadline) throws IOException {
        HttpURLConnection c = (HttpURLConnection) uri.toURL().openConnection();
        try {
            c.setUseCaches(false);
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(timeout(deadline));
            c.setReadTimeout(timeout(deadline));
            c.setRequestProperty("Accept", "text/html");
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("User-Agent", "LiveCount/1.0 (Android)");
            int status = c.getResponseCode();
            if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                return new Reply(c.getHeaderField("Location"), null);
            }
            if (status != 200) throw new IOException();
            if (!landing || c.getContentLength() > MAX_HTML) return new Reply(null, null);
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] block = new byte[8192];
                int n;
                while ((n = in.read(block)) != -1) {
                    timeout(deadline);
                    if (n > MAX_HTML - out.size()) throw new IOException();
                    out.write(block, 0, n);
                }
                return new Reply(null, new String(out.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally {
            c.disconnect();
        }
    }

    // A mobile session id is not a web room id. Accept only an unambiguous
    // pairing in one JSON object from the corresponding public share page.
    private static final Pattern SCRIPT = Pattern.compile("(?i)<script\\b[^>]*>");
    private static final Pattern END = Pattern.compile("(?i)</script\\s*>");
    private static final Pattern PUSH = Pattern.compile("\\b__pace_f\\.push\\(\\s*\\[\\s*1\\s*,\\s*");
    private static final Pattern FIELD = Pattern.compile(
            "\"(roomId|room_id|room_id_str|id_str|web_rid|webRid)\"\\s*:\\s*(?:\"([0-9]{1,19})\"|([0-9]{1,19}))\\s*(?=[,}])");

    private static String findWebId(String html, String session) {
        if (html.length() > MAX_HTML) return null;
        if (html.contains("__rsc_f")) return CountParser.sharedRoom(html, session);
        Matcher open = SCRIPT.matcher(html), close = END.matcher(html);
        StringBuilder scripts = new StringBuilder();
        int pos = 0;
        while (open.find(pos) && close.find(open.end())) {
            String body = html.substring(open.end(), close.start());
            pos = close.end();
            Matcher push = PUSH.matcher(body);
            int from = 0;
            while (push.find(from)) {
                int start = push.end();
                if (start >= body.length() || body.charAt(start) != '"') break;
                int end = skipQuoted(body, start);
                if (end < 0) return null;
                for (int i = start + 1; i < end - 1; i++) {
                    char ch = body.charAt(i);
                    if (ch == '\\') ch = body.charAt(++i);
                    scripts.append(ch);
                }
                from = end;
            }
            if (from == 0 && body.contains("\"web")) scripts.append('\n').append(body).append('\n');
        }
        String json = scripts.toString();
        String found = null;
        Matcher field = FIELD.matcher(json);
        String[] ids = new String[64], web = new String[64];
        int depth = 0;
        for (int i = 0; i < json.length();) {
            char ch = json.charAt(i);
            if (ch == '{') {
                if (++depth >= ids.length) return null;
                ids[depth] = web[depth] = null;
            } else if (ch == '}' && depth > 0) {
                if (session.equals(ids[depth]) && web[depth] != null) {
                    if (found != null && !found.equals(web[depth])) return null;
                    found = web[depth];
                }
                depth--;
            } else if (ch == '"') {
                if (depth > 0 && field.region(i, json.length()).lookingAt()) {
                    String key = field.group(1);
                    String val = field.group(2) == null ? field.group(3) : field.group(2);
                    if (key.startsWith("web")) {
                        if (!DIGITS.matcher(val).matches() || web[depth] != null) return null;
                        web[depth] = val;
                    } else {
                        if (ids[depth] != null && !val.equals(ids[depth])) return null;
                        ids[depth] = val;
                    }
                    i = field.end();
                } else {
                    i = skipQuoted(json, i);
                    if (i < 0) return null;
                }
                continue;
            }
            i++;
        }
        return found;
    }

    private static int skipQuoted(String s, int start) {
        for (int i = start + 1; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"') return i + 1;
            if (c == '\\') i++;
        }
        return -1;
    }
}
