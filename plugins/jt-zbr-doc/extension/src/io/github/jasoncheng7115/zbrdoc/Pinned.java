package io.github.jasoncheng7115.zbrdoc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;

import org.apache.http.HttpEntity;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.config.ConnectionConfig;
import org.apache.http.config.MessageConstraints;
import org.apache.http.config.RegistryBuilder;
import org.apache.http.config.SocketConfig;
import org.apache.http.conn.DnsResolver;
import org.apache.http.conn.socket.ConnectionSocketFactory;
import org.apache.http.conn.socket.PlainConnectionSocketFactory;
import org.apache.http.conn.ssl.DefaultHostnameVerifier;
import org.apache.http.conn.ssl.SSLConnectionSocketFactory;
import org.apache.http.conn.util.PublicSuffixMatcherLoader;
import org.apache.http.entity.ByteArrayEntity;
import org.apache.http.entity.ContentType;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClientBuilder;
import org.apache.http.impl.conn.BasicHttpClientConnectionManager;

/**
 * One HTTP call to a document server, on an address that was checked. The connection itself resolves the host name,
 * once, and gets only addresses that passed {@link #check}: a DNS answer that changes between a check and the
 * connection (DNS rebinding) cannot lead the call somewhere else. SNI, certificate and host name are those of the name,
 * not of the address; certificates are trusted as before (the TLS setup Zimbra installs for the whole JVM).
 *
 * Uses the Apache HttpClient that is part of Zimbra. No proxy, redirects, cookies, retries or connection reuse. At
 * its deadline the call is aborted, whether it is connecting, sending or reading; only the DNS lookup cannot be
 * interrupted (it takes as long as the system's resolver allows, then the call ends). {@link #DEADLINES} is one shared daemon thread that ends
 * when it is idle.
 */
final class Pinned {

    interface Resolver {
        InetAddress[] all(String host) throws UnknownHostException;
    }

    /** replaced by the unit tests only */
    static volatile Resolver resolver = InetAddress::getAllByName;

    private static final class AddressRefused extends UnknownHostException {
        private static final long serialVersionUID = 1L;
    }

    private static final ScheduledThreadPoolExecutor DEADLINES = new ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "jt-zbr-doc-deadline");
        t.setDaemon(true);
        return t;
    });

    static {
        DEADLINES.setRemoveOnCancelPolicy(true);
        DEADLINES.setKeepAliveTime(10, TimeUnit.SECONDS);
        DEADLINES.allowCoreThreadTimeOut(true);
    }

    private Pinned() {
    }

    /** All of a name's addresses must be allowed: no link-local, unspecified or multicast address. */
    static InetAddress[] check(InetAddress[] all) throws UnknownHostException {
        for (InetAddress a : all) {
            if (a.isLinkLocalAddress() || a.isAnyLocalAddress() || a.isMulticastAddress()) {
                throw new AddressRefused();
            }
        }
        return all;
    }

    /** GET (form null) or form POST; the body of a 200 answer. The message of the IOException is a short error code. */
    static byte[] call(URI u, byte[] form, int max, int timeoutMs, int totalMs) throws IOException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(1, totalMs));
        HttpRequestBase req;
        if (form == null) {
            req = new HttpGet(u);
        } else {
            HttpPost p = new HttpPost(u);
            p.setEntity(new ByteArrayEntity(form, ContentType.create("application/x-www-form-urlencoded")));
            req = p;
        }
        req.setHeader("User-Agent", "jt-zbr-doc");
        req.setHeader("Connection", "close");
        DnsResolver dns = name -> check(resolver.all(name));
        // the socket factory HttpsURLConnection would use; the verifier is strict whatever Zimbra's
        // ssl_allow_mismatched_certs says: a certificate for another name must never be able to serve discovery (proof
        // keys, editor URLs)
        BasicHttpClientConnectionManager one = new BasicHttpClientConnectionManager(RegistryBuilder.<ConnectionSocketFactory>create()
            .register("http", PlainConnectionSocketFactory.getSocketFactory())
            .register("https", new SSLConnectionSocketFactory(HttpsURLConnection.getDefaultSSLSocketFactory(),
                new DefaultHostnameVerifier(PublicSuffixMatcherLoader.getDefault()))).build(), null, null, dns);
        one.setSocketConfig(SocketConfig.custom().setSoTimeout(timeoutMs).build());
        one.setConnectionConfig(ConnectionConfig.custom().setMessageConstraints(
            MessageConstraints.custom().setMaxLineLength(16_384).setMaxHeaderCount(200).build()).build());
        CloseableHttpClient client = HttpClientBuilder.create().setConnectionManager(one).disableRedirectHandling()
            .disableAutomaticRetries().disableCookieManagement().disableAuthCaching().disableContentCompression()
            .setDefaultRequestConfig(RequestConfig.custom().setConnectTimeout(timeoutMs).setSocketTimeout(timeoutMs)
                .setRedirectsEnabled(false).build()).build();
        ScheduledFuture<?> end = DEADLINES.schedule(req::abort, Math.max(1, totalMs), TimeUnit.MILLISECONDS);
        CloseableHttpResponse r = null;
        try {
            r = client.execute(req);
            return body(r, max);
        } catch (Code e) {
            throw e;
        } catch (IOException | RuntimeException e) {
            // RuntimeException: the client is not made for an abort at the very moment it opens or releases the connection
            throw new IOException(System.nanoTime() - deadline >= 0 ? "timeout" : code(e));
        } finally {
            end.cancel(false);
            close(r);
            close(client);
        }
    }

    /**
     * The body of a 200 answer. An answer of known length that has arrived completely counts, also when the deadline
     * passes while the connection is being released. Without a length only a clean end shows that nothing is missing.
     */
    private static byte[] body(CloseableHttpResponse r, int max) throws IOException {
        int code = r.getStatusLine().getStatusCode();
        if (code >= 300 && code < 400) {
            throw new Code("redirect");
        }
        if (code != 200) {
            throw new Code("http_" + code);
        }
        HttpEntity e = r.getEntity();
        if (e == null) {
            return new byte[0];
        }
        long length = e.getContentLength();   // -1: not told
        if (length > max) {
            throw new Code("too_large");
        }
        // not closed on its own: closing a stream that is not at its end would read the rest; closing the response drops
        // the connection
        InputStream in = e.getContent();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[16_384];
        int want = length < 0 ? Integer.MAX_VALUE : (int) length;   // at most max, checked above
        while (out.size() < want) {   // the read that finds the end also releases the connection
            int n = in.read(buf);
            if (n == -1) {
                break;
            }
            if (out.size() + n > max) {
                throw new Code("too_large");
            }
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    /** Closing never changes the result; it can fail when the deadline aborts the call at the same moment. */
    private static void close(java.io.Closeable c) {
        try {
            if (c != null) {
                c.close();
            }
        } catch (IOException | RuntimeException e) {
            // nothing left to close
        }
    }

    /** An IOException whose message already is the short error code. */
    private static final class Code extends IOException {
        private static final long serialVersionUID = 1L;

        Code(String code) {
            super(code);
        }
    }

    private static String code(Exception e) {
        if (e instanceof AddressRefused) {
            return "address";
        }
        if (e instanceof UnknownHostException) {
            return "dns";
        }
        if (e instanceof SSLException) {
            return "tls";
        }
        // connect timeouts (ConnectTimeoutException) and read timeouts (SocketTimeoutException)
        return e instanceof java.io.InterruptedIOException ? "timeout" : "connect";
    }
}
