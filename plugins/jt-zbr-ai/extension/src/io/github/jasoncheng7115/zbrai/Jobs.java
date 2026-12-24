package io.github.jasoncheng7115.zbrai;

import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;

/**
 * Background AI jobs. AI answers take from seconds to minutes, so a request only starts a job and
 * the browser polls it; a job keeps running when the page is closed and can be cancelled.
 *
 * Limits (protect the AI server): at most one active job per user (a second one gets 409), at most
 * limits.maxConcurrent jobs talking to the AI at once per mailbox server, a bounded queue, and
 * limits.perUserDaily jobs per user per day. Finished jobs are kept for 10 minutes, in memory only.
 */
final class Jobs {

    enum State { queued, running, done, error, cancelled }

    interface Work {
        /** Runs in a worker thread; report progress with job.progress(); return the result. */
        JSONObject run(Job job) throws Exception;
    }

    static final class Job {
        final String id;
        final String accountId;
        final String user;
        final String feature;
        final long created = System.currentTimeMillis();
        volatile State state = State.queued;
        volatile String progress = "queued";
        volatile JSONObject result;
        volatile String error;
        volatile int errorStatus;
        volatile long finished;
        volatile String server = "";
        volatile String model = "";
        volatile int inTokens, outTokens;
        volatile Future<?> future;
        // live progress of a streamed answer
        volatile int liveThink, liveAnswer;
        volatile String preview;
        volatile long firstChunk;
        volatile String killedBy;
        volatile int partNo, partTotal;   // map-reduce progress (summary of a long thread)

        Job(String id, String accountId, String user, String feature) {
            this.id = id;
            this.accountId = accountId;
            this.user = user;
            this.feature = feature;
        }

        void progress(String p) {
            progress = p;
        }

        JSONObject view() throws org.json.JSONException {
            JSONObject o = new JSONObject().put("job", id).put("feature", feature).put("state", state.name())
                .put("progress", progress).put("elapsed", ((finished > 0 ? finished : System.currentTimeMillis()) - created) / 1000);
            if (result != null) {
                o.put("result", result);
            }
            if (error != null) {
                o.put("error", error);
                if (errorStatus > 0) {
                    o.put("status", errorStatus);
                }
            }
            if (inTokens + outTokens > 0) {
                o.put("inTokens", inTokens).put("outTokens", outTokens);
            }
            if (!model.isEmpty()) {
                o.put("model", model).put("server", server);
            }
            if (state == State.running && partTotal > 0) {
                o.put("part", partNo).put("parts", partTotal);
            }
            if (state == State.running && liveThink + liveAnswer > 0) {
                JSONObject live = new JSONObject().put("think", liveThink).put("answer", liveAnswer);
                if (preview != null && !preview.isEmpty()) {
                    live.put("preview", preview);
                }
                o.put("live", live);
            }
            if (killedBy != null) {
                o.put("byAdmin", true);
            }
            return o;
        }

        /** For the administrator's list: who, what, how far; never the mail or the answer. */
        JSONObject adminView() throws org.json.JSONException {
            long now = System.currentTimeMillis();
            JSONObject o = new JSONObject().put("job", id).put("user", user).put("feature", feature).put("state", state.name())
                .put("progress", progress).put("started", created)
                .put("elapsed", ((finished > 0 ? finished : now) - created) / 1000)
                .put("server", server).put("model", model)
                .put("think", liveThink).put("answer", liveAnswer).put("inTokens", inTokens).put("outTokens", outTokens);
            if (error != null) {
                o.put("error", error);
            }
            if (killedBy != null) {
                o.put("killedBy", killedBy);
            }
            if (finished > 0) {
                o.put("finished", finished);
            }
            return o;
        }
    }

    private static final long KEEP_MS = 10 * 60_000;
    private static final int QUEUE = 50;
    private static final int MAX_KEPT = 1000;
    private static final SecureRandom RNG = new SecureRandom();
    private static final Map<String, Job> JOBS = new ConcurrentHashMap<>();
    private static final Map<String, String> ACTIVE = new ConcurrentHashMap<>();          // accountId → job id
    private static final Map<String, AtomicInteger> DAILY = new ConcurrentHashMap<>();     // day|accountId → count
    private static final AtomicInteger THREADS = new AtomicInteger();
    private static final ThreadPoolExecutor POOL = new ThreadPoolExecutor(2, 2, 60, TimeUnit.SECONDS,
        new LinkedBlockingQueue<>(QUEUE), r -> {
            Thread t = new Thread(r, "jt-zbr-ai-" + THREADS.incrementAndGet());
            t.setDaemon(true);
            return t;
        });

    private Jobs() {
    }

    static final class Busy extends Exception {
        private static final long serialVersionUID = 1L;
        final String code;   // active, daily, queue

        Busy(String code) {
            super(code, null, false, false);
            this.code = code;
        }
    }

    static Job submit(String accountId, String user, String feature, Work work) throws Busy, org.json.JSONException {
        cleanup();
        Settings cfg = Settings.get();
        resize(cfg.limit("maxConcurrent"));
        String key = LocalDate.now() + "|" + accountId;
        AtomicInteger used = DAILY.computeIfAbsent(key, k -> new AtomicInteger());
        if (used.get() >= cfg.limit("perUserDaily")) {
            throw new Busy("daily");
        }
        byte[] b = new byte[16];
        RNG.nextBytes(b);
        Job job = new Job(HexFormat.of().formatHex(b), accountId, user, feature);
        if (ACTIVE.putIfAbsent(accountId, job.id) != null) {
            throw new Busy("active");
        }
        JOBS.put(job.id, job);
        try {
            job.future = POOL.submit(() -> execute(job, work));
        } catch (RejectedExecutionException e) {
            JOBS.remove(job.id);
            ACTIVE.remove(accountId, job.id);
            throw new Busy("queue");
        }
        used.incrementAndGet();
        return job;
    }

    /** The caller's own job only; anyone else's id looks like an unknown id. */
    static Job get(String accountId, String id) {
        Job j = id == null ? null : JOBS.get(id);
        if (j != null && expired(j, System.currentTimeMillis())) {
            JOBS.remove(id);
            return null;
        }
        return j != null && j.accountId.equals(accountId) ? j : null;
    }

    static boolean cancel(String accountId, String id) {
        Job j = get(accountId, id);
        if (j == null) {
            return false;
        }
        if (j.state == State.queued || j.state == State.running) {
            Future<?> f = j.future;
            if (f != null) {
                f.cancel(true);   // interrupts the worker, which aborts the HTTP call to the AI server
                POOL.remove((Runnable) f);   // a queued job leaves the queue now (a submit/cancel loop cannot fill it)
            }
            finish(j, State.cancelled, null, "cancelled");
        }
        return true;
    }

    /** Administrator: every job of this mailbox server, active first, then the ones finished in the last 10 minutes. */
    static org.json.JSONArray list() throws org.json.JSONException {
        cleanup();
        java.util.List<Job> all = new java.util.ArrayList<>(JOBS.values());
        all.sort((a, b) -> {
            boolean aa = a.finished == 0, bb = b.finished == 0;
            if (aa != bb) {
                return aa ? -1 : 1;
            }
            return Long.compare(b.created, a.created);
        });
        org.json.JSONArray out = new org.json.JSONArray();
        for (int i = 0; i < all.size() && i < 200; i++) {
            out.put(all.get(i).adminView());
        }
        return out;
    }

    /** Administrator: stop any user's job. */
    static Job kill(String id, String admin) {
        Job j = id == null ? null : JOBS.get(id);
        if (j == null) {
            return null;
        }
        if (j.state == State.queued || j.state == State.running) {
            j.killedBy = admin;
            Future<?> f = j.future;
            if (f != null) {
                f.cancel(true);
                POOL.remove((Runnable) f);
            }
            finish(j, State.cancelled, null, "admin_cancelled");
        }
        return j;
    }

    /** Extra AI calls of one job (summary parts) count against the user's daily limit too. */
    static void charge(String accountId, int calls) {
        if (calls > 0) {
            DAILY.computeIfAbsent(LocalDate.now() + "|" + accountId, k -> new AtomicInteger()).addAndGet(calls);
        }
    }

    static int remainingToday(String accountId) throws org.json.JSONException {
        AtomicInteger used = DAILY.get(LocalDate.now() + "|" + accountId);
        return Math.max(0, Settings.get().limit("perUserDaily") - (used == null ? 0 : used.get()));
    }

    /** Is the owner of a job still allowed to use its feature? Returns the error code, or null. */
    interface Permission {
        /** inUse: the AI server the next request goes to; null before the job starts */
        String refused(String accountId, String feature, Settings.Server inUse);
    }

    static volatile Permission permission = Feature::refusedNow;

    /**
     * 1.2.4: a job can wait in the queue and can send several requests. The account, the zimlet, the feature and its COS
     * are checked again before it starts and before each request; what was already sent cannot be taken back.
     */
    private static void stillAllowed(Job job, Settings.Server inUse) throws LlmClient.LlmException {
        String code = permission.refused(job.accountId, job.feature, inUse);
        if (code != null) {
            ZimbraLog.extensions.info("%s: %s job of %s stopped: %s", JtZbrAiExtension.NAME, job.feature, job.user, code);
            if (code.equals("account") || code.equals("not_enabled") || code.equals("feature_disabled")) {
                throw new LlmClient.Refused(code);
            }
            throw new LlmClient.LlmException(code, "AI server not usable");   // nothing sent; a search uses its keywords
        }
    }

    private static void execute(Job job, Work work) {
        if (job.state != State.queued) {
            return;
        }
        job.state = State.running;
        job.progress("running");
        try {
            // the whole job (all calls, retries, summary parts): 3 x the feature timeout
            int t = 120;
            try {
                t = Settings.get().feature(job.feature).timeoutSec;
            } catch (Exception e) {
                // keep the default
            }
            LlmClient.JOB_DEADLINE.set(System.nanoTime() + 3L * t * 1_000_000_000L);
            stillAllowed(job, null);
            LlmClient.GATE.set(s -> stillAllowed(job, s));
            JSONObject r = work.run(job);
            finish(job, State.done, r, null);
        } catch (InterruptedException e) {
            finish(job, State.cancelled, null, job.killedBy != null ? "admin_cancelled" : "cancelled");
            Thread.currentThread().interrupt();
        } catch (LlmClient.LlmException e) {
            job.errorStatus = e.status;
            finish(job, State.error, null, e.code);
        } catch (Feature.UserError e) {
            if ("message_not_found".equals(e.code) || "message_id".equals(e.code)) {
                Anomalies.record("item_not_found", Anomalies.WARN, job.user, "", "", 3);
            }
            finish(job, State.error, null, e.code);
        } catch (Throwable e) {   // also Errors (e.g. StackOverflowError): the job must end, or the user stays locked out
            ZimbraLog.extensions.warn("%s: %s job failed for %s: %s", JtZbrAiExtension.NAME, job.feature, job.user,
                e.getClass().getSimpleName());
            finish(job, State.error, null, "internal");
            if (e instanceof VirtualMachineError) {
                throw (VirtualMachineError) e;
            }
        } finally {
            LlmClient.JOB_DEADLINE.remove();
            LlmClient.GATE.remove();
            job.model = LlmClient.cleanModel(job.model, "?");
        }
    }

    private static synchronized void finish(Job job, State st, JSONObject result, String error) {
        if (job.finished > 0) {
            return;
        }
        job.result = result;
        job.error = error;
        job.state = st;
        job.progress = st.name();
        job.finished = System.currentTimeMillis();
        job.preview = null;
        ACTIVE.remove(job.accountId, job.id);
        Audit.job(job);
        Stats.record(job);
    }

    private static synchronized void resize(int n) {
        if (POOL.getMaximumPoolSize() != n) {
            if (n > POOL.getMaximumPoolSize()) {
                POOL.setMaximumPoolSize(n);
                POOL.setCorePoolSize(n);
            } else {
                POOL.setCorePoolSize(n);
                POOL.setMaximumPoolSize(n);
            }
        }
    }

    /** A result (it is about the user's mail) is kept for 10 minutes, whether or not anybody asks for it again. */
    static boolean expired(Job j, long now) {
        return j.finished > 0 && now - j.finished > KEEP_MS;
    }

    /** 1.2.4: once a minute, so finished results and kept summaries also leave the memory of a quiet server. */
    private static final java.util.concurrent.ScheduledThreadPoolExecutor SWEEP = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "jt-zbr-ai-sweep");
        t.setDaemon(true);
        return t;
    });
    static {
        SWEEP.scheduleWithFixedDelay(() -> {
            try {
                cleanup();
                Summary.purge();
            } catch (RuntimeException e) {
                // next minute again
            }
        }, 1, 1, TimeUnit.MINUTES);
    }

    private static void cleanup() {
        long now = System.currentTimeMillis();
        for (Iterator<Job> it = JOBS.values().iterator(); it.hasNext();) {
            Job j = it.next();
            if (expired(j, now)) {
                it.remove();
            }
        }
        if (JOBS.size() > MAX_KEPT) {   // many results at once: the oldest finished ones go first
            java.util.List<Job> done = new java.util.ArrayList<>(JOBS.values());
            done.removeIf(j -> j.finished == 0);
            done.sort((a, b) -> Long.compare(a.finished, b.finished));
            for (int i = 0; i < done.size() && JOBS.size() > MAX_KEPT; i++) {
                JOBS.remove(done.get(i).id);
            }
        }
        String today = LocalDate.now() + "|";
        DAILY.keySet().removeIf(k -> !k.startsWith(today));
    }

    static void shutdown() {
        POOL.shutdownNow();
        SWEEP.shutdownNow();
    }
}
