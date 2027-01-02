package io.github.jasoncheng7115.zbrwho;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.apache.http.HttpEntity;
import org.apache.http.client.config.CookieSpecs;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.entity.ByteArrayEntity;
import org.apache.http.entity.ContentType;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.DefaultHttpRequestRetryHandler;

import com.zimbra.common.account.Key;
import com.zimbra.common.localconfig.LC;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraHttpConnectionManager;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AuthToken;
import com.zimbra.cs.account.AuthTokenException;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;
import com.zimbra.cs.httpclient.URLUtil;
import com.zimbra.cs.service.AuthProvider;

/**
 * The way to the other mailbox servers as Zimbra goes it itself: its administration port, its internal HTTP client (with
 * the same checks of certificates) and a token of its system account, here one that ends soon.
 */
final class ZimbraLink implements Peers.Link, Servers.Source {
    private static final long LIFE = 40 * 60_000L, RENEW = 10 * 60_000L;
    private static final int CONNECT = 3000;
    /** not closed: the connections belong to Zimbra */
    private CloseableHttpClient client;
    private AuthToken token;
    private long made;

    /** the account Zimbra's servers use among themselves */
    static Account system() throws ServiceException {
        return Provisioning.getInstance().get(Key.AccountBy.adminName, LC.zimbra_ldap_user.value());
    }

    @Override
    public String own() throws ServiceException { return Provisioning.getInstance().getLocalServer().getId(); }

    @Override
    public List<Servers.One> all() throws ServiceException {
        List<Servers.One> l = new ArrayList<>();
        for (Server s : Provisioning.getInstance().getAllServers()) {
            java.util.Set<String> on = s.getMultiAttrSet(Provisioning.A_zimbraServiceEnabled);
            boolean mailbox = on.contains(Provisioning.SERVICE_MAILBOX), mta = on.contains("mta");
            String host = s.getServiceHostname(), url = mailbox && host != null ? URLUtil.getAdminURL(s, PeerHandler.PATH) : "";
            l.add(new Servers.One(s.getId(), s.getName(), url == null ? "" : url, host == null ? s.getName() : host, mailbox, mta));
        }
        return l;
    }

    private synchronized AuthToken token(AuthToken refused) throws ServiceException {
        long now = System.currentTimeMillis();
        if (token == null || token == refused || now - made > RENEW || now < made) {
            token = AuthProvider.getAuthToken(system(), now + LIFE, true, null);
            made = now;
        }
        return token;
    }

    private synchronized CloseableHttpClient client() {
        if (client == null) {
            client = ZimbraHttpConnectionManager.getInternalHttpConnMgr().newHttpClient().disableCookieManagement().disableRedirectHandling().disableContentCompression()
                .disableAuthCaching().setRetryHandler(new DefaultHttpRequestRetryHandler(1, true)).build();   // once more: a connection kept from before may be closed
        }
        return client;
    }

    @Override
    public Peers.Call call(Servers.One to, byte[] question, long millis, AtomicLong room) {
        long end = System.nanoTime() + millis * 1_000_000L;
        return new Peers.Call() {
            private volatile HttpPost now;
            private volatile boolean stopped;

            @Override
            public byte[] run() throws Peers.Problem {
                if (!to.url().startsWith("https://")) { throw new Peers.Problem("down", "no administration address"); }
                try {
                    AuthToken t = token(null);
                    try {
                        return once(t);
                    } catch (Peers.Problem p) {
                        if (!p.code.equals("session")) { throw p; }
                    }
                    Thread.sleep(300);   // the directory server over there may be a little behind
                    return once(token(t));
                } catch (Peers.Problem p) {
                    throw p.code.equals("session") ? new Peers.Problem("refused", "HTTP 401") : p;
                } catch (ServiceException | AuthTokenException e) {
                    throw new Peers.Problem("down", "no session for the other server: " + e.getClass().getSimpleName());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new Peers.Problem("slow", "stopped");
                } catch (SocketTimeoutException e) {
                    throw new Peers.Problem("slow", "timeout");
                } catch (org.apache.http.conn.ConnectTimeoutException e) {
                    throw new Peers.Problem("down", "timeout");
                } catch (javax.net.ssl.SSLException e) {
                    throw new Peers.Problem(stopped ? "slow" : "tls", e.getMessage());
                } catch (IOException e) {
                    throw new Peers.Problem(stopped ? "slow" : "down", e.getClass().getSimpleName() + " " + e.getMessage());
                }
            }

            private byte[] once(AuthToken t) throws IOException, AuthTokenException, Peers.Problem {
                int left = (int) Math.max(1, (end - System.nanoTime()) / 1_000_000L);
                HttpPost p = new HttpPost(to.url());
                p.setConfig(RequestConfig.custom().setConnectTimeout(Math.min(CONNECT, left)).setConnectionRequestTimeout(Math.min(CONNECT, left)).setSocketTimeout(left)
                    .setRedirectsEnabled(false).setCookieSpec(CookieSpecs.IGNORE_COOKIES).build());
                p.setHeader("Cookie", "ZM_ADMIN_AUTH_TOKEN=" + t.getEncoded());
                p.setHeader(Http.MARKER_HEADER, "1");
                p.setEntity(new ByteArrayEntity(question, ContentType.APPLICATION_JSON));
                now = p;
                if (stopped) { throw new Peers.Problem("slow", "stopped"); }
                try (CloseableHttpResponse r = client().execute(p)) {
                    int code = r.getStatusLine().getStatusCode();
                    HttpEntity e = r.getEntity();
                    if (code != 200 || e == null) {
                        p.abort();   // whatever comes with it is not read
                        throw new Peers.Problem(code == 401 ? "session" : code == 404 || code == 400 ? "old" : code == 429 || code == 503 ? "busy" : code == 403 || code == 409 ? "refused" : "broken", "HTTP " + code);
                    }
                    return body(e, p);
                } finally {
                    p.reset();
                }
            }

            private byte[] body(HttpEntity e, HttpPost p) throws IOException, Peers.Problem {
                ByteArrayOutputStream b = new ByteArrayOutputStream((int) Math.max(1024, Math.min(1 << 20, e.getContentLength())));
                byte[] buf = new byte[16384];
                InputStream in = e.getContent();
                for (int n; (n = in.read(buf)) >= 0;) {
                    String no = b.size() + n > Wire.MAX || room.addAndGet(-n) < 0 ? "large" : System.nanoTime() - end > 0 ? "slow" : "";
                    if (!no.isEmpty()) {
                        p.abort();
                        throw new Peers.Problem(no, "answer not read to its end");
                    }
                    b.write(buf, 0, n);
                }
                return b.toByteArray();
            }

            @Override
            public void stop() {
                stopped = true;
                HttpPost p = now;
                if (p != null) { p.abort(); }
            }
        };
    }
}
