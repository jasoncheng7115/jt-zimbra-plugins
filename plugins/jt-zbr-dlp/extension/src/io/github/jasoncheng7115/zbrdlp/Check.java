package io.github.jasoncheng7115.zbrdlp;

import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * What takes time, while the mail waits: first the pictures are read, one after the other, then the AI server is asked, two at a time. What is not
 * answered is tried again every minute until the time of the settings is over.
 */
final class Check {

    /** copies of mail that is only observed */
    static final int MAX_WATCHING = 200;
    private static final int THREADS = 2;
    private static final long ONE = TimeUnit.SECONDS.toNanos(180), PAUSE = 20_000, LAST = 60_000;

    private final Service service;
    private final Set<String> busy = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor pool = pool(THREADS), eyes = pool(1), after = pool(1);
    /** mail whose pictures are not read yet */
    private final Map<String, Waiting> line = new LinkedHashMap<>();
    /** when it was the turn of these senders last */
    private final Map<String, Long> turns = new LinkedHashMap<>();
    private long turn;
    /** cases whose pictures this server has read or tried to read */
    private final Set<String> tried = ConcurrentHashMap.newKeySet();
    private volatile String problem = "";
    private volatile long away;

    record Waiting(String id, String who, boolean held) { }

    Check(Service service) { this.service = service; }

    private static ThreadPoolExecutor pool(int threads) {
        return new ThreadPoolExecutor(threads, threads, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(Cases.MAX_LIVE + MAX_WATCHING), r -> {
            Thread t = new Thread(r, "jt-zbr-dlp-check");
            t.setDaemon(true);
            return t;
        });
    }

    void stop() {
        pool.shutdownNow();
        eyes.shutdownNow();
        after.shutdownNow();
    }

    void queue(Waiting w) { synchronized (line) { line.put(w.id, w); } }

    /** Held mail comes before mail that is only observed, and the senders take turns, so nobody can keep the others waiting with many pictures. */
    Waiting next() {
        synchronized (line) {
            Waiting best = null;
            for (Waiting w : line.values()) {
                if (best == null || w.held && !best.held || w.held == best.held && turns.getOrDefault(w.who, 0L) < turns.getOrDefault(best.who, 0L)) { best = w; }
            }
            if (best == null) { return null; }
            line.remove(best.id);
            turns.remove(best.who);
            turns.put(best.who, ++turn);
            if (turns.size() > 1000) { turns.remove(turns.keySet().iterator().next()); }
            return best;
        }
    }

    /** the last failure, until an answer comes again */
    String problem() { return problem; }

    void add(Cases.Case c) {
        String id = c.id();
        if (!busy.add(id)) { return; }
        boolean scan = c.json().has("scan");
        try {
            if (scan) {
                queue(new Waiting(id, c.user().isEmpty() ? c.json().optString("client") : c.user(), c.state().equals("checking")));
                eyes.execute(() -> {
                    Waiting w = next();
                    if (w != null) { run(w.id, true); }
                });
            } else {
                pool.execute(() -> run(id, false));
            }
        } catch (RejectedExecutionException e) {   // the next round
            synchronized (line) { line.remove(id); }
            busy.remove(id);
        }
    }

    private void run(String id, boolean scan) {
        boolean next = false;
        try {
            if (scan) { next = scan(id); } else { one(id); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            if (!Run.stopped()) { JtZbrDlpExtension.log("check of case " + id, e); }
        } finally {
            busy.remove(id);
        }
        Cases.Case x = next ? service.cases.get(id) : null;
        if (x != null) { add(x); }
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

    /** Reads the pictures. @return whether the AI server has to be asked now */
    private boolean scan(String id) throws IOException, JSONException, InterruptedException {
        Cases.Case c = service.cases.get(id);
        if (c == null || !c.state().equals("checking") && !c.state().equals("watching")) { return false; }
        Settings s = service.shared.get();
        if (!service.shared.known()) { return false; }
        if (s.mode == Settings.Mode.OFF) {   // switched off meanwhile
            finish(id, "", "", s);
            return false;
        }
        long left = c.time() + TimeUnit.MINUTES.toMillis(s.ocr.minutes()) - System.currentTimeMillis();
        Path mail = service.cases.mail(c);
        Letter l = null;
        Detect d = new Detect(Rules.words(s));
        // late, after a restart or behind much other mail: a short attempt all the same
        Ocr.Look look = s.ocr.on() ? service.ocr.look(s.ocr, Ocr.How.READ, System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(LAST, left))) : null;
        if (mail != null) {
            try {
                l = Letter.slowly(mail, d, s.pdf, look);
            } catch (IOException | RuntimeException e) {
                if (Run.stopped()) { return false; }
                JtZbrDlpExtension.log("check of case " + id, e);
                if (left > 0) { return false; }   // again in a minute
            }
        }
        if (Run.stopped() || Thread.currentThread().isInterrupted()) { throw new InterruptedException(); }   // the server stops: nothing is decided about pictures that were not read
        boolean next = service.scanned(id, s, l, d, look == null ? 0 : look.missed());
        if (next) { tried(id); } else { pass(id); }
        return next;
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
        long since = c.json().optLong("asked", c.time());
        boolean late = System.currentTimeMillis() - since > TimeUnit.MINUTES.toMillis(s.ai.minutes());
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
            if (late || System.currentTimeMillis() - since > TimeUnit.MINUTES.toMillis(s.ai.minutes())) { finish(id, "aiNone", "", s); }
        } catch (IOException | RuntimeException e) {   // this mail cannot be read: it must not wait for ever
            JtZbrDlpExtension.log("check of case " + id, e);
            if (late) { finish(id, "aiNone", "", s); }
        }
        if (done != null) { finish(id, done.violation() ? "ai" : done.whole() ? "" : "aiPart", done.violation() ? done.reason() : "", s); }
    }

    /** nobody there, so other mail gets no answer either */
    private static boolean gone(String code) { return code.equals("unreachable") || code.equals("timeout"); }

    private Ai.Answer ask(Settings s, Cases.Case c, Path mail) throws IOException, Ai.Failed, InterruptedException {
        String key = s.ai.key().isEmpty() ? "" : Secret.open(s.ai.key(), s.ai.url());
        if (key == null) { throw new Ai.Failed("key"); }
        Text t = new Text(s.ai.chars() * Ai.MAX_PARTS + 1);
        long end = System.nanoTime() + ONE;
        Ocr.Look look = s.ocr.on() ? service.ocr.look(s.ocr, tried(c.id()) ? Ocr.How.READ : Ocr.How.NONE, end) : null;   // read a moment ago; not after a restart
        Letter l = Letter.slowly(mail, t::add, s.pdf, look);
        JSONObject j = c.json();
        StringBuilder head = new StringBuilder("From: ").append(j.optString("userName", j.optString("fromName"))).append("\nTo (outside the company): ");
        JSONArray to = j.optJSONArray("to");
        for (int i = 0; to != null && i < Math.min(30, to.length()); i++) { head.append(i > 0 ? ", " : "").append(to.optString(i)); }
        if (j.optInt("toCount") > 30) { head.append(" and ").append(j.optInt("toCount") - 30).append(" more"); }
        head.append("\nSubject: ").append(l.subject);
        for (Letter.Item i : l.items.subList(0, Math.min(30, l.items.size()))) { head.append("\nAttachment: ").append(i.name()).append(i.read() ? "" : " (its content could not be read)"); }
        Ai.Answer a = Ai.ask(s.ai, key, head.toString(), t.b.toString(), System.nanoTime() + ONE);
        return l.damaged || look != null && look.missed() > 0 && !s.ocr.send() ? new Ai.Answer(a.violation(), a.reason(), false) : a;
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

    /** @return whether it is the first time */
    private boolean tried(String id) {
        if (tried.size() > 2 * (Cases.MAX_LIVE + MAX_WATCHING)) { tried.clear(); }
        return tried.add(id);
    }

    private void finish(String id, String code, String reason, Settings s) throws IOException, JSONException {
        service.checked(id, code, reason, s);
        tried.remove(id);
        pass(id);
    }

    /** Postfix puts a mail on hold only when it has all of it. What is not sent on here is sent by the round every minute. */
    private void pass(String id) {
        try {
            after.execute(() -> {
                try {
                    for (int i = 0; i < 4 && !service.pass(id); i++) { Thread.sleep(1500); }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } catch (Exception e) {
                    JtZbrDlpExtension.log("case " + id + " is not sent on yet", e);
                }
            });
        } catch (RejectedExecutionException e) {
            JtZbrDlpExtension.log("case " + id + " is sent on later", null);
        }
    }
}
