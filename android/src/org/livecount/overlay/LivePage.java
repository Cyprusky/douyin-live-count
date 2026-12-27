package org.livecount.overlay;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPInputStream;

/** Each sample is an ordinary, cookie-free request for one public room page. */
final class LivePage {
    static final class WaitRequired extends IOException {}

    static CountParser.Result fetch(String rid) throws IOException {
        if (rid == null || !rid.matches("[0-9]{1,18}")) throw new IOException();
        HttpURLConnection request = (HttpURLConnection) new URL("https://live.douyin.com/" + rid).openConnection();
        try {
            request.setInstanceFollowRedirects(false);
            request.setUseCaches(false);
            request.setConnectTimeout(8000);
            request.setReadTimeout(9000);
            request.setRequestProperty("User-Agent", "LiveCount/1.0");
            request.setRequestProperty("Accept", "text/html");
            request.setRequestProperty("Accept-Encoding", "gzip");
            int code = request.getResponseCode();
            if (code == 429 || code == 403) throw new WaitRequired();
            if (code != 200 || request.getContentLengthLong() > 6_000_000) throw new IOException();
            long start = System.nanoTime();
            try (InputStream raw = request.getInputStream();
                 InputStream in = "gzip".equalsIgnoreCase(request.getContentEncoding()) ? new GZIPInputStream(raw) : raw) {
                ByteArrayOutputStream out = new ByteArrayOutputStream(524288);
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) != -1) {
                    if (out.size() + n > 6_000_000 || System.nanoTime() - start > 15_000_000_000L
                            || Thread.currentThread().isInterrupted()) throw new IOException();
                    out.write(buf, 0, n);
                }
                return CountParser.parse(new String(out.toByteArray(), StandardCharsets.UTF_8), rid);
            }
        } finally { request.disconnect(); }
    }
}
