package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Base64;
import java.util.function.Supplier;
import java.util.zip.GZIPInputStream;

import com.zimbra.common.util.ZimbraLog;

/** Gets MaxMind's GeoLite2 City database with the administrator's own account, once a week. No address of a user is sent. */
final class Download implements Runnable {
    private static final String FROM = "https://download.maxmind.com/geoip/databases/GeoLite2-City/download?suffix=tar.gz";
    private static final long WEEK = 7 * 86_400_000L, AGAIN = 6 * 3_600_000L, MAX = 400L << 20;
    private final Path dir, file;
    private final Supplier<Settings> settings;
    private final Runnable done;
    private final Thread thread = new Thread(this, "jt-zbr-who-places");
    private boolean now, stop;
    private long tried;
    volatile String state = "";

    Download(Path dir, Supplier<Settings> settings, Runnable done) {
        this.dir = dir;
        this.file = dir.resolve("GeoLite2-City.mmdb");
        this.settings = settings;
        this.done = done;
        thread.setDaemon(true);
    }

    void start() { thread.start(); }

    synchronized void wake() { tried = 0; notifyAll(); }

    synchronized void now() { now = true; notifyAll(); }

    void stop() {
        synchronized (this) { stop = true; }
        thread.interrupt();
    }

    private synchronized boolean due() throws InterruptedException, IOException {
        while (!stop) {
            Settings s = settings.get();
            long t = System.currentTimeMillis();
            boolean on = s.places.equals("maxmind") && !s.account.isEmpty() && !s.key.isEmpty();
            boolean old = !Files.exists(file) || t - Files.getLastModifiedTime(file).toMillis() > WEEK;
            if (on && (now || old && t - tried > AGAIN)) {
                now = false;
                tried = t;
                return true;
            }
            now = false;
            wait(on ? AGAIN / 6 : WEEK);
        }
        return false;
    }

    @Override
    public void run() {
        try {
            while (due()) {
                state = "running";
                try {
                    fetch(settings.get());
                    state = "ok";
                    done.run();
                } catch (Lookup.Status e) {
                    state = e.status == 401 || e.status == 403 ? "refused" : e.status == 429 ? "busy" : "answer";
                } catch (IOException | RuntimeException e) {
                    state = "failed";
                    ZimbraLog.extensions.warn("%s: the places database could not be fetched: %s", JtZbrWhoExtension.PRODUCT, e.getClass().getSimpleName());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();   // the extension ends
        } catch (IOException e) {
            ZimbraLog.extensions.warn("%s: updates of the places database have stopped", JtZbrWhoExtension.PRODUCT, e);
        }
    }

    private void fetch(Settings s) throws IOException, InterruptedException {
        HttpClient c = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).followRedirects(HttpClient.Redirect.NEVER).build();
        String login = "Basic " + Base64.getEncoder().encodeToString((s.account + ":" + s.key).getBytes(StandardCharsets.UTF_8));
        HttpResponse<InputStream> r = c.send(HttpRequest.newBuilder(URI.create(FROM)).timeout(Duration.ofMinutes(5)).header("Authorization", login).build(), HttpResponse.BodyHandlers.ofInputStream());
        if (r.statusCode() == 302 || r.statusCode() == 307) {   // MaxMind sends the client to its storage; the key does not go there
            r.body().close();
            URI to = URI.create(FROM).resolve(r.headers().firstValue("location").orElse(""));
            if (!"https".equals(to.getScheme())) { throw new IOException("unexpected address"); }
            r = c.send(HttpRequest.newBuilder(to).timeout(Duration.ofMinutes(5)).build(), HttpResponse.BodyHandlers.ofInputStream());
        }
        try (InputStream body = Lookup.within(r.body(), 900)) {
            if (r.statusCode() != 200) { throw new Lookup.Status(r.statusCode()); }
            Path t = dir.resolve("GeoLite2-City.new");
            try {
                unpack(body, t);
                new Mmdb(t);   // only a database that can be read replaces the old one
                Files.move(t, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(t);
            }
        }
    }

    /** the one .mmdb file of a .tar.gz; names inside are never used as names on this server */
    static void unpack(InputStream packed, Path to) throws IOException {
        try (InputStream in = new GZIPInputStream(packed)) {
            byte[] h = new byte[512];
            for (int entries = 0; entries < 100 && in.readNBytes(h, 0, 512) == 512 && h[0] != 0; entries++) {
                String name = new String(h, 0, 100, StandardCharsets.ISO_8859_1).split("\0", 2)[0];
                long size;
                try {
                    size = Long.parseLong(new String(h, 124, 12, StandardCharsets.ISO_8859_1).split("\0", 2)[0].trim(), 8);
                } catch (NumberFormatException e) {
                    throw new IOException("no tar file");
                }
                if (size < 0 || size > MAX) { throw new IOException("too large"); }
                boolean it = name.endsWith(".mmdb");
                try (OutputStream o = it ? Files.newOutputStream(to) : OutputStream.nullOutputStream()) {
                    byte[] b = new byte[1 << 16];
                    for (long left = size; left > 0;) {
                        int n = in.read(b, 0, (int) Math.min(b.length, left));
                        if (n < 0) { throw new IOException("cut off"); }
                        o.write(b, 0, n);
                        left -= n;
                    }
                }
                if (it) { return; }
                in.skipNBytes((512 - size % 512) % 512);
            }
        }
        throw new IOException("no database inside");
    }
}
