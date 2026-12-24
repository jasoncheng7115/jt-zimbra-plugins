package io.github.jasoncheng7115.zbrai;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLContext;

import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.config.RegistryBuilder;
import org.apache.http.config.SocketConfig;
import org.apache.http.conn.ConnectTimeoutException;
import org.apache.http.conn.DnsResolver;
import org.apache.http.conn.socket.ConnectionSocketFactory;
import org.apache.http.conn.socket.PlainConnectionSocketFactory;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.entity.ByteArrayEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.conn.BasicHttpClientConnectionManager;
import org.apache.http.impl.conn.SystemDefaultRoutePlanner;

/**
 * 1.2.4: one HTTP request to an AI server, on an address that was checked. The host name is resolved once, by the
 * connection itself: exactly the addresses that pass {@link UrlGuard} are connected to, so a DNS answer that changes
 * between the check and the connection (DNS rebinding) cannot send mail or the API key somewhere else. TLS is not
 * touched: SNI, certificate and host name are checked for the name, not the address.
 *
 * Uses the Apache HttpClient that is part of Zimbra. The request runs in its own thread and hands the answer over in
 * pieces through a small queue (a fast server cannot flood the memory); {@link #close} ends it at once from outside,
 * also while it waits for the server. No redirects, no cookies, no automatic retries, one connection per request.
 */
final class Wire implements AutoCloseable {

    /** The name points somewhere else than when the server was checked, or to an address that is never allowed. */
    static final class AddressRefused extends UnknownHostException {
        private static final long serialVersionUID = 1L;

        AddressRefused() {
            super("address refused");
        }
    }

    /**
     * The certificate is checked for the name by Java itself during the handshake (as the java.net.http client of 1.2.3
     * did, so every certificate that worked still does); the second look only makes sure that it was the same name.
     */
    private static final class Tls extends SSLConnectionSocketFactory {
        Tls(SSLContext ctx) {
            super(ctx, (name, session) -> name.equalsIgnoreCase(session.getPeerHost()));
        }

        @Override
        protected void prepareSocket(javax.net.ssl.SSLSocket s) {
            javax.net.ssl.SSLParameters p = s.getSSLParameters();
            p.setEndpointIdentificationAlgorithm("HTTPS");
            s.setSSLParameters(p);
        }
    }

    interface Resolver {
        InetAddress[] all(String host) throws UnknownHostException;
    }

    /** replaced by the unit tests only */
    static volatile Resolver resolver = InetAddress::getAllByName;

    /** the end of the answer (then {@link #error} tells whether it is complete) */
    static final byte[] END = new byte[0];
    private static final AtomicInteger THREADS = new AtomicInteger();
    private static final int CHUNK = 16 * 1024;

    private final ArrayBlockingQueue<byte[]> queue = new ArrayBlockingQueue<>(32);
    private final HttpRequestBase request;
    private final CloseableHttpClient client;
    private volatile boolean closed;
    private final java.util.concurrent.CountDownLatch headers = new java.util.concurrent.CountDownLatch(1);
    volatile int status;
    volatile String contentType = "";
    volatile IOException error;

    /** Starts the request. kind: what the server was when it was checked (null: only internal addresses). */
    Wire(URI base, UrlGuard.Kind kind, String path, Map<String, String> head, String body, int readSeconds) throws IOException {
        URI target = URI.create(base.toString() + path);
        if (body == null) {
            request = new HttpGet(target);
        } else {
            HttpPost p = new HttpPost(target);
            p.setEntity(new ByteArrayEntity(body.getBytes(StandardCharsets.UTF_8)));
            request = p;
        }
        head.forEach(request::setHeader);
        request.setHeader("Connection", "close");
        String host = base.getHost();
        DnsResolver dns = name -> {
            InetAddress[] all = resolver.all(name);
            if (same(name, host)) {   // anything else is the proxy this JVM is set up with
                check(all, kind);
            }
            return all;
        };
        SSLContext tls;
        try {
            tls = SSLContext.getDefault();
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        BasicHttpClientConnectionManager one = new BasicHttpClientConnectionManager(RegistryBuilder.<ConnectionSocketFactory>create()
            .register("http", PlainConnectionSocketFactory.getSocketFactory())
            .register("https", new Tls(tls)).build(), null, null, dns);
        int read = (int) Math.min(Integer.MAX_VALUE, (readSeconds + 30) * 1000L);   // the caller's deadline comes first
        one.setConnectionConfig(org.apache.http.config.ConnectionConfig.custom().setMessageConstraints(
            org.apache.http.config.MessageConstraints.custom().setMaxLineLength(16 * 1024).setMaxHeaderCount(200).build()).build());
        one.setSocketConfig(SocketConfig.custom().setSoTimeout(read).build());
        client = HttpClientBuilder.create().setConnectionManager(one).disableRedirectHandling().disableAutomaticRetries()
            .disableCookieManagement().disableAuthCaching().disableContentCompression()
            .setRoutePlanner(new SystemDefaultRoutePlanner(ProxySelector.getDefault()))
            .setDefaultRequestConfig(RequestConfig.custom().setConnectTimeout(10_000).setSocketTimeout(read)
                .setRedirectsEnabled(false).build()).build();
        Thread t = new Thread(this::run, "jt-zbr-ai-http-" + THREADS.incrementAndGet());
        t.setDaemon(true);
        t.start();
    }

    private static boolean same(String a, String b) {
        return bare(a).equalsIgnoreCase(bare(b));
    }

    private static String bare(String h) {
        return h.startsWith("[") && h.endsWith("]") ? h.substring(1, h.length() - 1) : h;
    }

    static void check(InetAddress[] all, UrlGuard.Kind kind) throws AddressRefused {
        try {
            if (UrlGuard.classify(all) != (kind == null ? UrlGuard.Kind.INTERNAL : kind)) {
                throw new AddressRefused();
            }
        } catch (IllegalArgumentException e) {
            throw new AddressRefused();
        }
    }

    private void run() {
        try (CloseableHttpResponse r = client.execute(request)) {
            org.apache.http.Header type = r.getFirstHeader("Content-Type");
            contentType = type == null || type.getValue() == null ? "" : type.getValue();
            status = r.getStatusLine().getStatusCode();
            headers.countDown();
            HttpEntity e = r.getEntity();
            if (e != null) {
                InputStream in = e.getContent();   // closed by close() / the response
                byte[] b = new byte[CHUNK];
                for (int n; !closed && (n = in.read(b)) >= 0;) {
                    if (n > 0) {
                        put(java.util.Arrays.copyOf(b, n));
                    }
                }
            }
        } catch (IOException e) {
            error = e;
        } catch (InterruptedException e) {
            error = new java.io.InterruptedIOException();
        } catch (RuntimeException | Error e) {
            error = new IOException(e.getClass().getSimpleName());
        } finally {
            try {
                put(END);
            } catch (InterruptedException e) {
                // nobody reads any more
            }
            headers.countDown();
            shut();
        }
    }

    private void put(byte[] b) throws InterruptedException {
        while (!closed && !queue.offer(b, 200, TimeUnit.MILLISECONDS)) {
            // the reader is slower than the server
        }
    }

    /** Waits for the status line; false when it did not come in time. Throws when the request failed before it. */
    boolean await(long nanos) throws InterruptedException, IOException {
        if (!headers.await(nanos, TimeUnit.NANOSECONDS)) {
            return false;
        }
        if (status == 0) {
            throw error != null ? error : new IOException("no answer");
        }
        return true;
    }

    /** The next piece, {@link #END} at the end, null when nothing came in time. */
    byte[] next(long nanos) throws InterruptedException {
        return queue.poll(nanos, TimeUnit.NANOSECONDS);
    }

    static boolean connectTimeout(IOException e) {
        return e instanceof ConnectTimeoutException;
    }

    private void shut() {
        try {
            client.close();
        } catch (IOException | RuntimeException e) {
            // closing only
        }
    }

    @Override
    public void close() {
        closed = true;
        try {
            request.abort();   // closes the socket, whatever the request is waiting for
        } catch (RuntimeException e) {
            // the request thread is releasing the same connection at this moment (IllegalStateException of the library):
            // it is being closed either way, and an answer already received stays valid
        }
        queue.clear();
        shut();
    }
}
