package io.github.jasoncheng7115.zbrwho;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Asks the other mailbox servers, all at once, for a limited time. Every answer is there completely or the server is named
 * as missing. Each server has its own few threads, so one that hangs does not hold up the others.
 */
final class Peers {
    static final int MAX_SERVERS = 50, THREADS = 3, WAITING = 50, BUDGET = 32 << 20;
    private final long time, pause;
    private final Link link;
    private final Consumer<String> log;
    private final Map<String, Lane> lanes = new HashMap<>();
    private boolean closed;

    /** why a server is missing */
    static final class Problem extends Exception {
        private static final long serialVersionUID = 1L;
        final String code;

        Problem(String code, String more) {
            super(more, null, false, false);
            this.code = code;
        }
    }

    interface Link { Call call(Servers.One to, byte[] question, long millis, AtomicLong room); }

    interface Call {
        /** the answer, or why there is none; reads at most "room" bytes */
        byte[] run() throws Problem;
        /** from another thread: ends it at once */
        void stop();
    }

    /** @param problem "" when there is an answer */
    static final class Answer {
        final Servers.One from;
        final int place;
        byte[] data;
        String problem;
        final String hash;
        final long sent, came;

        Answer(Servers.One from, int place, String hash, byte[] data, String problem, long sent, long came) {
            this.from = from;
            this.place = place;
            this.hash = hash;
            this.data = data;
            this.problem = problem;
            this.sent = sent;
            this.came = came;
        }
    }

    private static final class Lane {
        ThreadPoolExecutor pool;
        long restUntil;
        String problem = "";
    }

    private record Going(Servers.One to, int place, String hash, Call call, Future<byte[]> future, AtomicBoolean started, String problem) { }

    Peers(Link link, long time, long pause, Consumer<String> log) {
        this.link = link;
        this.time = time;
        this.pause = pause;
        this.log = log;
    }

    private synchronized Lane lane(String id) {
        Lane l = lanes.computeIfAbsent(id, x -> new Lane());
        if (l.pool == null) {
            l.pool = new ThreadPoolExecutor(THREADS, THREADS, 30, TimeUnit.SECONDS, new LinkedBlockingQueue<>(WAITING), r -> {
                Thread t = new Thread(r, "jt-zbr-who-peer");
                t.setDaemon(true);
                return t;
            });
            l.pool.allowCoreThreadTimeOut(true);
        }
        return l;
    }

    /** servers that are not there any more */
    private synchronized void tidy(Set<String> ids) {
        lanes.entrySet().removeIf(e -> {
            if (ids.contains(e.getKey())) { return false; }
            if (e.getValue().pool != null) { e.getValue().pool.shutdownNow(); }
            return true;
        });
    }

    /**
     * @param others all other servers, the first one has place 1 (this server has 0); @param only the id of the one to ask, or ""
     * @param question makes the question for a server; @param anyway also the ones that did not answer a moment ago
     */
    List<Answer> ask(List<Servers.One> others, String only, Function<Servers.One, String> question, boolean anyway) {
        List<Answer> out = new ArrayList<>();
        if (others.isEmpty()) { return out; }
        Set<String> ids = new java.util.HashSet<>();
        for (Servers.One s : others) { ids.add(s.id()); }
        tidy(ids);
        long sent = System.currentTimeMillis(), end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(time);
        AtomicLong room = new AtomicLong(BUDGET);
        List<Going> going = new ArrayList<>();
        for (int i = 0; i < others.size(); i++) {
            Servers.One s = others.get(i);
            if (!only.isEmpty() && !only.equals(s.id())) { continue; }
            going.add(start(s, i + 1, question, room, anyway));
        }
        for (Going g : going) {
            byte[] data = null;
            String problem = g.problem();
            if (problem.isEmpty()) {
                try {
                    data = g.future().get(Math.max(1, end - System.nanoTime()), TimeUnit.NANOSECONDS);
                    ended(g.to(), "", "");
                } catch (TimeoutException e) {
                    g.future().cancel(true);
                    g.call().stop();
                    problem = g.started().get() ? "slow" : "busy";
                    ended(g.to(), problem, "no answer in time");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    g.future().cancel(true);
                    g.call().stop();
                    problem = "busy";
                } catch (ExecutionException e) {
                    Throwable c = e.getCause();
                    problem = c instanceof Problem p ? p.code : "broken";
                    ended(g.to(), problem, String.valueOf(c instanceof Problem ? c.getMessage() : c));
                } catch (java.util.concurrent.CancellationException e) {
                    problem = "busy";
                }
            }
            out.add(new Answer(g.to(), g.place(), g.hash(), data, problem, sent, System.currentTimeMillis()));
        }
        return out;
    }

    private synchronized Going start(Servers.One s, int place, Function<Servers.One, String> question, AtomicLong room, boolean anyway) {
        AtomicBoolean started = new AtomicBoolean();
        if (closed) { return new Going(s, place, "", null, null, started, "busy"); }
        if (place > MAX_SERVERS) { return new Going(s, place, "", null, null, started, "many"); }
        Lane l = lane(s.id());
        if (!anyway && System.nanoTime() - l.restUntil < 0 && !l.problem.isEmpty()) { return new Going(s, place, "", null, null, started, l.problem); }
        byte[] q = question.apply(s).getBytes(StandardCharsets.UTF_8);
        Call c = link.call(s, q, time, room);
        try {
            return new Going(s, place, Wire.hash(q), c, l.pool.submit(() -> { started.set(true); return c.run(); }), started, "");
        } catch (RejectedExecutionException e) {
            return new Going(s, place, "", null, null, started, "busy");
        }
    }

    /** one line in the log when it changes; a server that is away is left alone for a while */
    private synchronized void ended(Servers.One s, String problem, String more) {
        Lane l = lanes.get(s.id());
        if (l == null) { return; }
        if (problem.equals("busy")) { return; }
        if (!problem.equals(l.problem)) { log.accept("server " + s.name() + (problem.isEmpty() ? ": answers again" : ": " + problem + " (" + Text.clean(more, 200) + ")")); }
        l.problem = problem;
        l.restUntil = System.nanoTime() + (problem.matches("down|slow|tls") ? TimeUnit.MILLISECONDS.toNanos(pause) : 0);
    }

    synchronized void stop() {
        closed = true;
        for (Lane l : lanes.values()) { if (l.pool != null) { l.pool.shutdownNow(); } }
        lanes.clear();
    }
}
