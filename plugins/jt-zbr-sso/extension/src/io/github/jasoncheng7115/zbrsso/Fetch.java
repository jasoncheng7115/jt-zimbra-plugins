package io.github.jasoncheng7115.zbrsso;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Flow;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/** Requests from this server to the identity provider: https only, no redirects, limits for time and size. */
final class Fetch {

    private static final int MAX_BYTES = 512 * 1024;
    private static final Duration WAIT = Duration.ofSeconds(10);

    private final HttpClient http;

    static final class Answer {
        final int status;
        final String body;
        /** The "Date" header, or null. */
        final String date;

        Answer(int status, String body, String date) {
            this.status = status;
            this.body = body;
            this.date = date;
        }
    }

    /** @param ca a certificate authority as PEM, or empty for the ones this server trusts anyway. */
    Fetch(String ca) throws GeneralSecurityException, IOException {
        HttpClient.Builder b = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NEVER).connectTimeout(WAIT)
                .version(HttpClient.Version.HTTP_1_1);
        if (!ca.isEmpty()) {
            b.sslContext(trust(ca));
        }
        http = b.build();
    }

    /** Trusts only what is in this text. */
    static SSLContext trust(String pem) throws GeneralSecurityException, IOException {
        KeyStore ks = KeyStore.getInstance(KeyStore.getDefaultType());
        ks.load(null, null);
        int n = 0;
        for (Certificate c : CertificateFactory.getInstance("X.509")
                .generateCertificates(new ByteArrayInputStream(pem.getBytes(StandardCharsets.US_ASCII)))) {
            ks.setCertificateEntry("ca" + n++, c);
        }
        if (n == 0 || n > 20) {
            throw new GeneralSecurityException("no certificate");
        }
        TrustManagerFactory t = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        t.init(ks);
        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(null, t.getTrustManagers(), Rand.RNG);
        return ctx;
    }

    Answer get(String address) throws IOException {
        return send(request(address).GET());
    }

    Answer post(String address, String form, String authorization) throws IOException {
        HttpRequest.Builder b = request(address).header("Content-Type", "application/x-www-form-urlencoded");
        if (authorization != null) {
            b.header("Authorization", authorization);
        }
        return send(b.POST(HttpRequest.BodyPublishers.ofString(form, StandardCharsets.US_ASCII)));
    }

    private static HttpRequest.Builder request(String address) throws IOException {
        if (!DomainSettings.httpsAddress(address)) {
            throw new IOException("not an https address");
        }
        return HttpRequest.newBuilder(URI.create(address)).timeout(WAIT).header("Accept", "application/json")
                .header("User-Agent", JtZbrSsoExtension.PRODUCT);
    }

    /** The limit counts for the whole answer: a provider that sends the first bytes and then nothing must not keep a thread. */
    private Answer send(HttpRequest.Builder b) throws IOException {
        CompletableFuture<HttpResponse<byte[]>> f = http.sendAsync(b.build(), info -> new Limited());
        try {
            HttpResponse<byte[]> r = f.get(WAIT.toMillis(), TimeUnit.MILLISECONDS);
            return new Answer(r.statusCode(), new String(r.body(), StandardCharsets.UTF_8), r.headers().firstValue("Date").orElse(null));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("interrupted", e);
        } catch (TimeoutException e) {
            throw new IOException("no complete answer in time", e);
        } catch (ExecutionException e) {
            throw new IOException(e.getCause());
        } finally {
            f.cancel(true);   // no effect when it is finished
        }
    }

    /** Collects an answer up to MAX_BYTES. */
    private static final class Limited implements HttpResponse.BodySubscriber<byte[]> {
        private final CompletableFuture<byte[]> done = new CompletableFuture<>();
        private final ByteArrayOutputStream out = new ByteArrayOutputStream();
        private Flow.Subscription from;

        @Override
        public CompletionStage<byte[]> getBody() {
            return done;
        }

        @Override
        public void onSubscribe(Flow.Subscription s) {
            from = s;
            s.request(Long.MAX_VALUE);
        }

        @Override
        public void onNext(List<ByteBuffer> part) {
            for (ByteBuffer p : part) {
                if (done.isDone() || out.size() + p.remaining() > MAX_BYTES) {
                    from.cancel();
                    done.completeExceptionally(new IOException("the answer is too large"));
                    return;
                }
                byte[] x = new byte[p.remaining()];
                p.get(x);
                out.write(x, 0, x.length);
            }
        }

        @Override
        public void onError(Throwable t) {
            done.completeExceptionally(t);
        }

        @Override
        public void onComplete() {
            done.complete(out.toByteArray());
        }
    }
}
