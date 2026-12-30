package io.github.jasoncheng7115.zbrdlp;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** The checks by the AI server, two at a time, while the mail waits. What is not answered is tried again every minute until the time of the settings is over. */
final class Check {

    /** copies of mail that is only observed */
    static final int MAX_WATCHING = 200;
    private static final int THREADS = 2;
    private static final long ONE = TimeUnit.SECONDS.toNanos(180), PAUSE = 20_000;

    private final Service service;
    private final Set<String> busy = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor pool = new ThreadPoolExecutor(THREADS, THREADS, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(Cases.MAX_LIVE + MAX_WATCHING), r -> {
        Thread t = new Thread(r, "jt-zbr-dlp-check");
        t.setDaemon(true);
        return t;
    });
    private volatile String problem = "";
    private volatile long away;

    Check(Service service) { this.service = service; }

    void stop() { pool.shutdownNow(); }

    /** the last failure, until an answer comes again */
    String problem() { return problem; }

    void add(String id) {
        if (!busy.add(id)) { return; }
        try {
            pool.execute(() -> {
                try {
                    one(id);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    JtZbrDlpExtension.log("check of case " + id, e);
                } finally {
                    busy.remove(id);
                }
            });
        } catch (RejectedExecutionException e) {   // the next round
            busy.remove(id);
        }
    }

    /** the rules that asked become the ones that fit */
    static JSONObject add(JSONObject o, String code) throws JSONException {
        JSONArray h = o.getJSONArray("hits"), a = o.getJSONArray("ask");
        for (int i = 0; i < a.length(); i++) {
            a.getJSONObject(i).getJSONArray("why").put(code + ":1");
            h.put(a.getJSONObject(i));
        }
        o.remove("ask");
        return o;
    }

    private void one(String id) throws IOException, JSONException, InterruptedException {
        Cases.Case c = service.cases.get(id);
        if (c == null || !c.state().equals("checking") && !c.state().equals("watching")) { return; }
        Settings s = service.shared.get();
        if (!service.shared.known()) { return; }
        if (s.mode == Settings.Mode.OFF || !s.ai.on()) {   // switched off meanwhile
            finish(id, "", "", s);
            return;
        }
        Path mail = service.cases.mail(c);
        boolean late = System.currentTimeMillis() - c.time() > TimeUnit.MINUTES.toMillis(s.ai.minutes());
        if (mail == null) {
            finish(id, "aiNone", "", s);
            return;
        }
        Ai.Answer done = null;
        try {
            if (!late && System.currentTimeMillis() - away < PAUSE) { return; }   // it did not answer a moment ago
            if (late && gone(problem)) { throw new Ai.Failed(problem); }
            Ai.Answer a = ask(s, c, mail);
            problem = "";
            done = a;
        } catch (Ai.Failed e) {
            if (!e.code.equals(problem)) { JtZbrDlpExtension.log("the AI server gave no answer: " + e.code, null); }
            problem = e.code;
            if (gone(e.code)) { away = System.currentTimeMillis(); }
            if (late || System.currentTimeMillis() - c.time() > TimeUnit.MINUTES.toMillis(s.ai.minutes())) { finish(id, "aiNone", "", s); }
        } catch (IOException | RuntimeException e) {   // this mail cannot be read: it must not wait for ever
            JtZbrDlpExtension.log("check of case " + id, e);
            if (late) { finish(id, "aiNone", "", s); }
        }
        if (done != null) { finish(id, done.violation() ? "ai" : done.whole() ? "" : "aiPart", done.violation() ? done.reason() : "", s); }
    }

    /** nobody there, so other mail gets no answer either */
    private static boolean gone(String code) { return code.equals("unreachable") || code.equals("timeout"); }

    private static Ai.Answer ask(Settings s, Cases.Case c, Path mail) throws IOException, Ai.Failed, InterruptedException {
        String key = s.ai.key().isEmpty() ? "" : Secret.open(s.ai.key(), s.ai.url());
        if (key == null) { throw new Ai.Failed("key"); }
        Text t = new Text(s.ai.chars() * Ai.MAX_PARTS + 1);
        Letter l = Letter.read(mail, t::add, s.pdf);
        JSONObject j = c.json();
        StringBuilder head = new StringBuilder("From: ").append(j.optString("userName", j.optString("fromName"))).append("\nTo (outside the company): ");
        JSONArray to = j.optJSONArray("to");
        for (int i = 0; to != null && i < Math.min(30, to.length()); i++) { head.append(i > 0 ? ", " : "").append(to.optString(i)); }
        if (j.optInt("toCount") > 30) { head.append(" and ").append(j.optInt("toCount") - 30).append(" more"); }
        head.append("\nSubject: ").append(l.subject);
        for (Letter.Item i : l.items.subList(0, Math.min(30, l.items.size()))) { head.append("\nAttachment: ").append(i.name()).append(i.read() ? "" : " (its content could not be read)"); }
        return Ai.ask(s.ai, key, head.toString(), t.b.toString(), System.nanoTime() + ONE);
    }

    /** the texts of a mail one after the other, up to a limit; the same text in two forms only once */
    static final class Text {
        final StringBuilder b = new StringBuilder();
        private final StringBuilder seen = new StringBuilder();
        private final int max;
        Text(int max) { this.max = max; }
        void add(String s) {
            String l = b.length() < max ? Letter.letters(s) : "";
            if (l.isEmpty() || seen.indexOf(l) >= 0) { return; }
            seen.append(l).append(' ');
            b.append(s, 0, Math.min(s.length(), max - b.length())).append('\n');
        }
    }

    private void finish(String id, String code, String reason, Settings s) throws IOException, JSONException, InterruptedException {
        service.checked(id, code, reason, s);
        for (int i = 0; i < 4 && !service.pass(id); i++) { Thread.sleep(1500); }   // Postfix puts it on hold only when it has all of it; later the round every minute
    }
}
