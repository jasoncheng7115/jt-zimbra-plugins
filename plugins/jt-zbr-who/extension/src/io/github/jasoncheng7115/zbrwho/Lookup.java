package io.github.jasoncheng7115.zbrwho;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.HashSet;
import java.util.Hashtable;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.naming.NamingException;
import javax.naming.directory.Attribute;
import javax.naming.directory.InitialDirContext;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Name and place of an address. A page never waits for it: it gets what is known and asks again. Four threads, a bounded
 * queue and a bounded memory; answers are kept for a day, failures for ten minutes.
 */
final class Lookup {
    private static final int KEEP = 20_000, MAX_ANSWER = 1 << 18;
    private static final long DAY = 86_400_000L, SOON = 600_000L;

    record Place(String country, String city, double lat, double lon) { }

    record Known(String name, String nameFrom, Place place, long until) { }

    private final Map<String, Known> known = new LinkedHashMap<>(256, 0.75f, true) {
        private static final long serialVersionUID = 1L;
        @Override protected boolean removeEldestEntry(Map.Entry<String, Known> e) { return size() > KEEP; }
    };
    private final Set<String> asked = new HashSet<>();
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(2000), r -> {
        Thread t = new Thread(r, "jt-zbr-who-lookup");
        t.setDaemon(true);
        return t;
    });
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(4)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final Path database;
    private Settings settings;
    private int round;
    private Mmdb mmdb;
    volatile String problem = "";

    Lookup(Path database, Settings s) {
        this.database = database;
        pool.allowCoreThreadTimeOut(true);
        use(s);
    }

    /** new settings or a new database: ask everything again */
    synchronized void use(Settings s) {
        settings = s;
        round++;
        known.clear();
        problem = "";
        mmdb = null;
        if (s.places.equals("maxmind") && Files.exists(database)) {
            try { mmdb = new Mmdb(database); } catch (IOException e) { problem = "database"; }
        }
    }

    synchronized long databaseBuilt() { return mmdb == null ? 0 : mmdb.built; }

    /** @return what is known, or null while it is being looked up */
    synchronized Known get(String ip) {
        Known k = known.get(ip);
        long now = System.currentTimeMillis();
        if ((k == null || k.until() < now) && asked.add(ip)) {
            Settings s = settings;
            Mmdb m = mmdb;
            int r = round;
            try {
                pool.execute(() -> {
                    Known n = null;
                    try {
                        n = ask(ip, s, m);
                    } finally {
                        synchronized (this) {
                            asked.remove(ip);
                            if (n != null && r == round) { known.put(ip, n); }
                        }
                    }
                });
            } catch (java.util.concurrent.RejectedExecutionException e) {
                asked.remove(ip);
            }
        }
        return k;
    }

    private Known ask(String ip, Settings s, Mmdb m) {
        String name = "", from = "";
        Place place = null;
        boolean failed = false;
        if (s.ipamNames && !s.ipamToken.isEmpty()) {
            try {
                JSONArray a = ipam(s, "/api/v1/addresses?exact=true&page_size=1&q=" + enc(ip)).optJSONArray("items");
                JSONObject o = a == null || a.length() == 0 ? null : a.optJSONObject(0);
                name = o == null || o.isNull("hostname") ? "" : host(o.optString("hostname", ""));
                from = name.isEmpty() ? "" : "ipam";
                solved("ipam");
            } catch (IOException | JSONException e) {
                failed = true;
                problem = "ipam";
            }
        }
        if (name.isEmpty() && s.dns) {
            try {
                name = ptr(ip);
                from = name.isEmpty() ? "" : "dns";
            } catch (NamingException | IOException e) {
                failed = true;
            }
        }
        if (!Address.internal(ip)) {
            try {
                if (s.places.equals("ipam") && !s.ipamToken.isEmpty()) {
                    JSONObject o = ipam(s, "/api/v1/tools/geoip?ip=" + enc(ip));
                    String error = o.isNull("error") ? "" : o.optString("error", "");
                    if (error.isEmpty()) {
                        place = place(o.optString("country_iso", ""), o.isNull("city") ? "" : o.optString("city", ""), o.optDouble("latitude"), o.optDouble("longitude"));
                        solved("ipam_places");
                    } else if (!error.startsWith("not_found")) {   // "not_found: AddressNotFoundError": the database works, but does not have it
                        failed = true;
                        problem = "ipam_places";
                    }
                } else if (m != null) {
                    place = place(m.get(InetAddress.getByName(ip)));
                }
            } catch (IOException | JSONException e) {
                failed = true;
                problem = s.places;
            }
        }
        return new Known(name, from, place, System.currentTimeMillis() + (failed ? SOON : DAY));
    }

    /** it works again: the page need not warn any longer */
    private synchronized void solved(String what) { if (problem.equals(what)) { problem = ""; } }

    private static Place place(Map<?, ?> m) {
        if (m == null) { return null; }
        Map<?, ?> c = map(m.get("country")), l = map(m.get("location")), city = map(map(m.get("city")).get("names"));
        Object lat = l.get("latitude"), lon = l.get("longitude"), iso = c.get("iso_code"), n = city.get("en");
        return place(iso == null ? "" : iso.toString(), n == null ? "" : n.toString(), lat instanceof Double ? (Double) lat : Double.NaN, lon instanceof Double ? (Double) lon : Double.NaN);
    }

    private static Map<?, ?> map(Object o) { return o instanceof Map ? (Map<?, ?>) o : Map.of(); }

    static Place place(String iso, String city, double lat, double lon) {
        if (!iso.matches("[A-Z]{2}")) { return null; }
        boolean on = Math.abs(lat) <= 90 && Math.abs(lon) <= 180;   // false for NaN
        return new Place(iso, Text.clean(city, 80), on ? lat : Double.NaN, on ? lon : Double.NaN);
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    /** host names come from whoever owns the address: only what can be a name */
    static String host(String s) {
        s = s.trim();
        if (s.endsWith(".")) { s = s.substring(0, s.length() - 1); }
        return s.length() <= 253 && s.matches("[\\p{L}\\p{N}_][\\p{L}\\p{N}_.-]*") ? s : "";
    }

    private static String ptr(String ip) throws NamingException, IOException {
        byte[] a = InetAddress.getByName(ip).getAddress();
        StringBuilder q = new StringBuilder();
        for (int i = a.length - 1; i >= 0; i--) {
            if (a.length == 4) { q.append(a[i] & 255).append('.'); } else { q.append(Integer.toHexString(a[i] & 15)).append('.').append(Integer.toHexString(a[i] >> 4 & 15)).append('.'); }
        }
        q.append(a.length == 4 ? "in-addr.arpa" : "ip6.arpa");
        Hashtable<String, String> env = new Hashtable<>();
        env.put("java.naming.factory.initial", "com.sun.jndi.dns.DnsContextFactory");
        env.put("com.sun.jndi.dns.timeout.initial", "1500");
        env.put("com.sun.jndi.dns.timeout.retries", "2");
        InitialDirContext c = new InitialDirContext(env);
        try {
            Attribute r = c.getAttributes("dns:/" + q, new String[] {"PTR"}).get("PTR");
            return r == null || r.size() == 0 ? "" : host(String.valueOf(r.get(0)));
        } catch (javax.naming.NameNotFoundException e) {
            return "";
        } finally {
            c.close();
        }
    }

    private JSONObject ipam(Settings s, String path) throws IOException, JSONException {
        HttpRequest q = HttpRequest.newBuilder(URI.create(s.ipamUrl + path)).timeout(Duration.ofSeconds(8))
            .header("Authorization", "Bearer " + s.ipamToken).header("Accept", "application/json").build();
        return new JSONObject(new String(body(q, MAX_ANSWER), StandardCharsets.UTF_8));
    }

    static final class Status extends IOException {
        private static final long serialVersionUID = 1L;
        final int status;
        Status(int status) { super("HTTP " + status); this.status = status; }
    }

    /** the time limit of a request ends with its headers: this one closes the answer after so many seconds */
    static InputStream within(InputStream in, int seconds) {
        CompletableFuture.delayedExecutor(seconds, TimeUnit.SECONDS).execute(() -> {
            try { in.close(); } catch (IOException e) { com.zimbra.common.util.ZimbraLog.extensions.debug("answer closed", e); }
        });
        return in;
    }

    private byte[] body(HttpRequest q, int max) throws IOException {
        HttpResponse<InputStream> r;
        try {
            r = http.send(q, HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        }
        try (InputStream in = within(r.body(), 8)) {
            if (r.statusCode() != 200) { throw new Status(r.statusCode()); }
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            for (int n; (n = in.read(b)) >= 0;) {
                if (o.size() + n > max) { throw new IOException("answer too large"); }
                o.write(b, 0, n);
            }
            return o.toByteArray();
        }
    }

    /** for the button "test": "" or what is wrong; asks with the settings given, saved or not */
    String test(Settings s) {
        if (s.ipamUrl.isEmpty() || s.ipamToken.isEmpty()) { return "missing"; }
        try {
            ipam(s, "/api/v1/addresses?page_size=1");
            if (s.places.equals("ipam")) {
                JSONObject o = ipam(s, "/api/v1/tools/geoip?ip=192.0.2.1");   // in no database: "not found" says that there is one
                String error = o.isNull("error") ? "" : o.optString("error", "");
                if (!error.isEmpty() && !error.startsWith("not_found")) { return "no_places"; }
            }
            return "";
        } catch (Status e) {
            return e.status == 401 || e.status == 403 ? "refused" : e.status == 429 ? "busy" : "answer";
        } catch (javax.net.ssl.SSLException e) {
            return "certificate";
        } catch (IOException | IllegalArgumentException e) {
            return "connection";
        } catch (JSONException e) {
            return "answer";
        }
    }

    void stop() { pool.shutdownNow(); }
}
