package io.github.jasoncheng7115.zbrai;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;

/**
 * One code path for every AI server: the OpenAI-compatible /v1 API (Ollama, Strata, vLLM,
 * llama.cpp, LM Studio and most cloud services speak it).
 *
 * Structured answers: response_format json_schema (strict) → json_object → none, remembering per
 * server what worked; the answer is parsed leniently (reasoning blocks and code fences removed)
 * and always validated by the caller. Cut-off answers are retried with a larger output budget.
 * With a progress listener the answer is streamed (server-sent events) so the user sees how far the model is;
 * servers that refuse streaming are remembered and asked without it. Every call has a hard deadline
 * (timeoutSec for the whole answer, not only for the first byte).
 * Never follows redirects; the API key goes only to the configured URL; responses are capped.
 * Logs status, timing and a short error body, never the key or the prompt.
 */
final class LlmClient {

    private static final int MAX_RESPONSE = 4 * 1024 * 1024;
    private static final Pattern THINK = Pattern.compile("(?s)<think>.*?</think>");
    private static final Pattern TRUNCATED = Pattern.compile("structured_output_failed|output_truncated|maximum context|max_tokens");

    private static final HttpClient HTTP = HttpClient.newBuilder()
        .followRedirects(HttpClient.Redirect.NEVER)
        .connectTimeout(Duration.ofSeconds(10))
        .version(HttpClient.Version.HTTP_1_1)
        .build();

    /** server URL → 0 json_schema, 1 json_object, 2 no response_format. */
    private static final Map<String, Integer> MODE = new ConcurrentHashMap<>();
    /** server URL + model that refused stream=true (a gateway may route each model to a different backend) */
    private static final Map<String, Boolean> NO_STREAM = new ConcurrentHashMap<>();
    /** server URL + model that refused reasoning_effort */
    private static final Map<String, Boolean> NO_EFFORT = new ConcurrentHashMap<>();
    private static final int MAX_LINE = 1024 * 1024;
    private static final long MAX_STREAM = 8L * 1024 * 1024;   // bytes per call, streamed or not
    private static final long PROGRESS_MS = 400;

    /** System.nanoTime() by which the current job must be finished (all its calls, retries and parts together). */
    static final ThreadLocal<Long> JOB_DEADLINE = new ThreadLocal<>();

    static void shutdown() {
        // nothing to stop: calls end by their own deadline
    }

    /** Live progress of a streamed answer: reasoning chunks, answer chunks, the answer text so far. */
    interface Progress {
        void update(int thinkChunks, int answerChunks, String contentSoFar);
    }

    private LlmClient() {
    }

    interface Validator {
        /** @return null when valid, else a short description of what is wrong (sent back to the model once). */
        String check(JSONObject answer) throws Exception;
    }

    static final class LlmException extends Exception {
        private static final long serialVersionUID = 1L;
        final String code;   // auth, model, unreachable, busy (no answer started in time), timeout, truncated, invalid, server, cancelled
        final int status;    // HTTP status from the AI server, 0 when there was none

        LlmException(String code, String detail) {
            this(code, detail, 0);
        }

        LlmException(String code, String detail, int status) {
            super(code + (detail == null ? "" : ": " + detail));
            this.code = code;
            this.status = status;
        }
    }

    static final class Result {
        JSONObject answer;
        String text;
        String model;
        String mode;
        int inTokens, outTokens;
        double seconds;
    }

    // ---------------------------------------------------------------- public API

    static JSONArray listModels(Settings.Server s, int timeoutSec) throws LlmException, InterruptedException {
        try {
            return listModels0(s, timeoutSec);
        } catch (JSONException e) {
            throw new LlmException("server", "invalid response");
        }
    }

    private static JSONArray listModels0(Settings.Server s, int timeoutSec) throws LlmException, InterruptedException, JSONException {
        Resp r = send(s, "GET", "/models", null, timeoutSec, null);
        if (r.status != 200) {
            throw statusError(r);
        }
        JSONArray out = new JSONArray();
        JSONArray data = new JSONObject(r.body).optJSONArray("data");
        for (int i = 0; data != null && i < data.length() && i < 500; i++) {
            String id = data.getJSONObject(i).optString("id", "");
            if (!id.isEmpty()) {
                out.put(id);
            }
        }
        return out;
    }

    /** A structured (JSON) answer that matches schema and passes validator. */
    static Result chatJson(Settings.Server s, String model, JSONArray messages, String schemaName, Object schema,
                           int maxTokens, int timeoutSec, Validator validator) throws LlmException, InterruptedException {
        return chatJson(s, model, messages, schemaName, schema, maxTokens, timeoutSec, validator, null);
    }

    /** Same, streamed when progress is not null. */
    static Result chatJson(Settings.Server s, String model, JSONArray messages, String schemaName, Object schema,
                           int maxTokens, int timeoutSec, Validator validator, Progress progress)
            throws LlmException, InterruptedException {
        return chatJson(s, model, messages, schemaName, schema, maxTokens, timeoutSec, validator, progress, "");
    }

    /** think: reasoning_effort (none, low, medium, high) or "" for the model's default. */
    static Result chatJson(Settings.Server s, String model, JSONArray messages, String schemaName, Object schema,
                           int maxTokens, int timeoutSec, Validator validator, Progress progress, String think)
            throws LlmException, InterruptedException {
        try {
            return chatJson0(s, model, messages, schemaName, schema, maxTokens, timeoutSec, validator, progress, think);
        } catch (JSONException e) {
            throw new LlmException("server", "invalid response");
        }
    }

    private static Result chatJson0(Settings.Server s, String model, JSONArray messages, String schemaName, Object schema,
                           int maxTokens, int timeoutSec, Validator validator, Progress progress, String think)
            throws LlmException, InterruptedException, JSONException {
        long t0 = System.nanoTime();
        int budget = Math.max(maxTokens, 1024);
        int mode = MODE.getOrDefault(s.url, 0);
        boolean revalidated = false;
        int truncations = 0;
        JSONArray msgs = new JSONArray(messages.toString());
        if (external(s)) {   // an AI service outside the company: no one-time tokens from links (reset / login links)
            for (int i = 0; i < msgs.length(); i++) {
                JSONObject m = msgs.getJSONObject(i);
                m.put("content", withoutQueries(m.optString("content")));
            }
        }
        Result res = new Result();
        while (true) {
            JSONObject body = new JSONObject()
                .put("model", model)
                .put("messages", msgs)
                .put("temperature", 0)
                .put("max_tokens", budget);
            if (think != null && !think.isEmpty() && !NO_EFFORT.containsKey(s.url + "\n" + model)) {
                body.put("reasoning_effort", think);
            }
            if (mode == 0) {
                body.put("response_format", new JSONObject().put("type", "json_schema")
                    .put("json_schema", new JSONObject().put("name", schemaName).put("strict", true).put("schema", schema)));
            } else if (mode == 1) {
                body.put("response_format", new JSONObject().put("type", "json_object"));
            }
            boolean stream = progress != null && !NO_STREAM.containsKey(s.url + "\n" + model);
            Resp r = sendWithRetry(s, "/chat/completions", streamBody(body, stream), timeoutSec, stream ? progress : null);
            if (stream && (r.status == 400 || r.status == 422)) {
                // maybe the server cannot stream: ask the same without streaming; remember only if that works
                Resp plain = sendWithRetry(s, "/chat/completions", streamBody(body, false), timeoutSec, null);
                if (plain.status == 200) {
                    NO_STREAM.put(s.url + "\n" + model, Boolean.TRUE);
                    ZimbraLog.extensions.info("%s llm: host=%s model=%s does not stream; using plain answers", JtZbrAiExtension.NAME,
                        r.host, model.replaceAll("[\\p{Cntrl}]", " "));
                }
                r = plain;
            }
            if ((r.status == 400 || r.status == 422) && body.has("reasoning_effort")) {
                // the server does not take reasoning_effort: ask without it and remember
                NO_EFFORT.put(s.url + "\n" + model, Boolean.TRUE);
                ZimbraLog.extensions.info("%s llm: host=%s model=%s refused reasoning_effort; using the model's default",
                    JtZbrAiExtension.NAME, r.host, model.replaceAll("[\\p{Cntrl}]", " "));
                continue;
            }
            if (r.status != 200 && TRUNCATED.matcher(r.body).find() && truncations < 2) {
                truncations++;
                budget = Math.min(Math.max(budget * 2, 4096), 16384);
                continue;
            }
            if ((r.status == 400 || r.status == 422 || r.status == 500 || r.status == 501) && mode < 2) {
                mode++;   // server does not support this response_format: fall back
                continue;
            }
            if (r.status != 200) {
                throw statusError(r);
            }
            String finish, content;
            if (r.streamed) {
                finish = r.finish;
                content = r.content;
                res.inTokens += r.inTokens;
                res.outTokens += r.outTokens;
                res.model = cleanModel(r.model, model);
            } else {
                if (!depthOk(r.body)) {
                    throw new LlmException("server", "nested too deeply");
                }
                JSONObject resp = new JSONObject(r.body);
                JSONObject choice = resp.getJSONArray("choices").getJSONObject(0);
                finish = choice.optString("finish_reason", "");
                content = choice.getJSONObject("message").optString("content", "");
                JSONObject usage = resp.optJSONObject("usage");
                if (usage != null) {
                    res.inTokens += usage.optInt("prompt_tokens", 0);
                    res.outTokens += usage.optInt("completion_tokens", 0);
                }
                res.model = cleanModel(resp.optString("model", model), model);
            }
            if ("length".equals(finish)) {
                if (truncations < 2 && budget < 16384) {
                    truncations++;
                    budget = Math.min(Math.max(budget * 2, 4096), 16384);
                    continue;
                }
                throw new LlmException("truncated", null);
            }
            JSONObject answer = lenientJson(content);
            if (answer != null) {
                ModelText.cleanJson(answer);   // byte tokens, invisible characters, digits: before any check sees it
            }
            String problem;
            try {
                problem = answer == null ? "the answer is not a JSON object" : validator.check(answer);
            } catch (Exception e) {
                problem = "the JSON object does not have the required structure";
            }
            if (problem != null) {
                if (revalidated) {
                    throw new LlmException("invalid", problem);
                }
                revalidated = true;
                msgs.put(new JSONObject().put("role", "assistant").put("content", clip(content, 4000)));
                msgs.put(new JSONObject().put("role", "user").put("content",
                    "Your answer was invalid: " + problem + ". Answer again with only the JSON object that matches the schema."));
                continue;
            }
            MODE.put(s.url, mode);
            res.answer = answer;
            res.text = content;
            res.mode = mode == 0 ? "json_schema" : mode == 1 ? "json_object" : "plain";
            res.seconds = (System.nanoTime() - t0) / 1e9;
            return res;
        }
    }

    /**
     * The request text. Not parsed again: a schema given as text (org.json.JSONString) keeps its key order, and the
     * model writes the keys in that order.
     */
    private static String streamBody(JSONObject body, boolean stream) throws JSONException {
        String b = body.toString();
        return b.substring(0, b.length() - 1) + ",\"stream\":" + stream + (stream ? ",\"stream_options\":{\"include_usage\":true}" : "") + "}";
    }

    // ---------------------------------------------------------------- parsing

    static final int MAX_DEPTH = 64;

    /**
     * org.json parses recursively: deeply nested input ("[[[[...") from a client or an AI server would overflow the stack.
     * Brackets inside strings do not count.
     */
    static boolean depthOk(String s) {
        int depth = 0;
        boolean str = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (str) {
                if (c == '\\') {
                    i++;
                } else if (c == '"') {
                    str = false;
                }
            } else if (c == '"') {
                str = true;
            } else if (c == '{' || c == '[') {
                if (++depth > MAX_DEPTH) {
                    return false;
                }
            } else if (c == '}' || c == ']') {
                depth--;
            }
        }
        return true;
    }

    /** The model name the AI server reports, if it looks like one; otherwise the configured name (logs, stats). */
    static String cleanModel(String reported, String configured) {
        return reported != null && reported.matches("^[A-Za-z0-9._:/@+\\-]{1,100}$") ? reported : configured;
    }

    /** Removes <think>...</think> blocks in one linear pass (an unclosed block runs to the end). */
    static String stripThink(String content) {
        StringBuilder b = new StringBuilder(content.length());
        int i = 0;
        while (true) {
            int a = content.indexOf("<think>", i);
            if (a < 0) {
                return b.append(content, i, content.length()).toString();
            }
            b.append(content, i, a);
            int e = content.indexOf("</think>", a + 7);
            if (e < 0) {
                return b.toString();
            }
            i = e + 8;
        }
    }

    /** Removes reasoning blocks and code fences, then takes the first '{' to the last '}'. */
    static JSONObject lenientJson(String content) {
        if (content == null) {
            return null;
        }
        String c = stripThink(content);
        int a = c.indexOf('{');
        int b = c.lastIndexOf('}');
        if (a < 0 || b <= a) {
            return null;
        }
        String j = c.substring(a, b + 1);
        if (!depthOk(j)) {
            return null;
        }
        try {
            return new JSONObject(j);
        } catch (Exception e) {
            return null;
        }
    }

    // ---------------------------------------------------------------- HTTP

    private static final class Resp {
        int status;
        String body;
        double seconds;
        String host;
        // streamed answers
        boolean streamed;
        String content = "";
        String finish = "";
        String model;
        int inTokens, outTokens;
    }

    private static final Pattern URL_QUERY = Pattern.compile("(?i)\\b((?:https?|hxxps?)://[^\\s\"'<>?#\\\\]+)[?#][^\\s\"'<>\\\\]*");

    /** Links keep scheme, host and path; query and fragment (where tokens live) become "?[...]". */
    static String withoutQueries(String text) {
        return URL_QUERY.matcher(text).replaceAll("$1?[\u2026]");
    }

    static boolean external(Settings.Server s) {
        try {
            return UrlGuard.classify(UrlGuard.parse(s.url)) == UrlGuard.Kind.EXTERNAL;
        } catch (Exception e) {
            return true;
        }
    }

    /** Waits, but never past the job deadline. */
    private static void pause(long ms) throws InterruptedException, LlmException {
        Long end = JOB_DEADLINE.get();   // System.nanoTime() based
        if (end != null) {
            long left = (end - System.nanoTime()) / 1_000_000L;
            if (left <= ms + 1000) {
                throw new LlmException("timeout", "no time left to retry");
            }
        }
        Thread.sleep(ms);
    }

    /** Transient failures (502/503/504, timeouts): wait 20 s, then 60 s; 3 tries; not after a call that took > 180 s. */
    private static Resp sendWithRetry(Settings.Server s, String path, String body, int timeoutSec, Progress progress)
            throws LlmException, InterruptedException {
        long[] waits = { 20_000, 60_000 };
        for (int attempt = 0;; attempt++) {
            Resp r;
            try {
                r = send(s, "POST", path, body, timeoutSec, progress);
            } catch (LlmException e) {
                if (!e.code.equals("unreachable") || attempt >= waits.length) {
                    throw e;
                }
                pause(waits[attempt]);
                continue;
            }
            boolean transientStatus = (r.status == 502 || r.status == 503 || r.status == 504)
                && !TRUNCATED.matcher(r.body).find();
            if (!transientStatus || attempt >= waits.length || r.seconds > 180) {
                return r;
            }
            pause(waits[attempt]);
        }
    }

    /** End of the body / failure, put on the chunk queue by {@link Body}. */
    private static final byte[] END = new byte[0];

    /**
     * Collects the response body into a queue. The worker polls the queue with a timeout, so the deadline, a user
     * cancel (thread interrupt) and an administrator stop end the call at once even when the server sends nothing:
     * a blocking InputStream from java.net.http does not react to interrupts.
     */
    private static final class Body implements HttpResponse.BodySubscriber<Void> {
        final java.util.concurrent.LinkedBlockingQueue<byte[]> q = new java.util.concurrent.LinkedBlockingQueue<>();
        volatile java.util.concurrent.Flow.Subscription sub;
        volatile Throwable error;

        @Override
        public java.util.concurrent.CompletionStage<Void> getBody() {
            return java.util.concurrent.CompletableFuture.completedFuture(null);
        }

        @Override
        public void onSubscribe(java.util.concurrent.Flow.Subscription s) {
            sub = s;
            s.request(1);   // one item at a time: the worker asks for the next one (a fast server cannot flood memory)
        }

        void next() {
            java.util.concurrent.Flow.Subscription s = sub;
            if (s != null) {
                s.request(1);
            }
        }

        @Override
        public void onNext(java.util.List<java.nio.ByteBuffer> items) {
            int n = 0;
            for (java.nio.ByteBuffer bb : items) {
                n += bb.remaining();
            }
            byte[] b = new byte[n];
            int at = 0;
            for (java.nio.ByteBuffer bb : items) {
                int len = bb.remaining();
                bb.get(b, at, len);
                at += len;
            }
            q.add(b);   // possibly empty: the worker still asks for the next item
        }

        @Override
        public void onError(Throwable t) {
            error = t;
            q.add(END);
        }

        @Override
        public void onComplete() {
            q.add(END);
        }

        void cancel() {
            java.util.concurrent.Flow.Subscription s = sub;
            if (s != null) {
                s.cancel();
            }
        }
    }

    private static Resp send(Settings.Server s, String method, String path, String body, int timeoutSec, Progress progress)
            throws LlmException, InterruptedException {
        URI base = UrlGuard.parse(s.url);
        HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base.toString() + path))
            .timeout(Duration.ofSeconds(timeoutSec))
            .header("Accept", progress != null ? "text/event-stream, application/json" : "application/json")
            .header("User-Agent", "jt-zbr-ai/" + JtZbrAiExtension.version());
        if (s.key != null && !s.key.isEmpty()) {
            b.header("Authorization", "Bearer " + s.key);
        }
        if (body != null) {
            b.header("Content-Type", "application/json").method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        Resp r = new Resp();
        r.host = base.getHost() + (base.getPort() > 0 ? ":" + base.getPort() : "");
        long t0 = System.nanoTime();
        long deadline = t0 + timeoutSec * 1_000_000_000L;   // the whole call, not only the wait for the headers
        Long jobEnd = JOB_DEADLINE.get();
        if (jobEnd != null) {
            if (jobEnd - t0 <= 0) {
                throw new LlmException("timeout", "job deadline");
            }
            deadline = Math.min(deadline, jobEnd);
        }
        Body sink = new Body();
        Sse[] sseRef = { null };
        java.util.concurrent.CompletableFuture<HttpResponse<Void>> cf = HTTP.sendAsync(b.build(), info -> sink);
        try {
            // 1. response headers
            HttpResponse<Void> hr = null;
            while (hr == null) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    throw new HttpTimeoutException("deadline");
                }
                try {
                    hr = cf.get(Math.min(left, 500_000_000L), TimeUnit.NANOSECONDS);
                } catch (java.util.concurrent.TimeoutException e) {
                    // keep waiting until the deadline
                } catch (java.util.concurrent.ExecutionException e) {
                    Throwable c = e.getCause();
                    if (c instanceof HttpTimeoutException) {
                        throw (HttpTimeoutException) c;
                    }
                    throw c instanceof IOException ? (IOException) c : new IOException(c);
                }
            }
            r.status = hr.statusCode();
            String type = hr.headers().firstValue("Content-Type").orElse("").toLowerCase(java.util.Locale.ROOT);
            boolean sse = progress != null && r.status == 200 && type.startsWith("text/event-stream");
            // 2. body, chunk by chunk
            java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
            Sse parser = sse ? new Sse(r, progress) : null;
            sseRef[0] = parser;
            long total = 0;
            while (true) {
                long left = deadline - System.nanoTime();
                if (left <= 0) {
                    throw new HttpTimeoutException("deadline");
                }
                byte[] chunk = sink.q.poll(Math.min(left, 500_000_000L), TimeUnit.NANOSECONDS);
                if (chunk == null) {
                    continue;
                }
                if (chunk == END) {
                    if (sink.error != null) {
                        throw sink.error instanceof IOException ? (IOException) sink.error : new IOException(sink.error);
                    }
                    break;
                }
                total += chunk.length;
                if (total > MAX_STREAM) {   // whatever the content type: a server sending endlessly is stopped
                    throw new LlmException("server", "response too large");
                }
                sink.next();
                if (parser != null) {
                    if (parser.feed(chunk)) {
                        break;   // [DONE] or an error inside the stream
                    }
                } else {
                    if (all.size() + chunk.length > MAX_RESPONSE) {
                        throw new LlmException("server", "response too large");
                    }
                    all.write(chunk, 0, chunk.length);
                }
            }
            if (parser != null) {
                parser.finish();
            } else {
                r.body = new String(all.toByteArray(), StandardCharsets.UTF_8);
            }
        } catch (HttpTimeoutException e) {
            r.seconds = (System.nanoTime() - t0) / 1e9;
            // asked for a stream but not one token came: the AI server is busy (queue) or still loading the model
            boolean nothing = progress != null && (sseRef[0] == null || sseRef[0].think + sseRef[0].answer == 0);
            log(r, nothing ? "timeout, no answer started" : "timeout");
            throw new LlmException(nothing ? "busy" : "timeout", null);
        } catch (IOException e) {
            r.seconds = (System.nanoTime() - t0) / 1e9;
            log(r, e.getClass().getSimpleName());
            throw new LlmException("unreachable", e.getClass().getSimpleName());
        } finally {
            sink.cancel();          // closes the connection when we stop early (deadline, cancel, error)
            cf.cancel(true);
        }
        r.seconds = (System.nanoTime() - t0) / 1e9;
        if (r.status >= 300) {
            log(r, "HTTP error, " + (r.body == null ? 0 : r.body.length()) + " bytes");   // the body may echo mail content
        }
        if (r.status >= 300 && r.status < 400) {
            throw new LlmException("server", "redirect refused");
        }
        return r;
    }

    /**
     * OpenAI-style server-sent events: "data: {chunk}" lines, "data: [DONE]" at the end. Answer text comes in
     * choices[0].delta.content, reasoning (thinking models) in delta.reasoning_content or delta.reasoning.
     * Lines are split on bytes, so a UTF-8 character cut between two network chunks stays whole.
     */
    private static final class Sse {
        final Resp r;
        final Progress progress;
        final java.io.ByteArrayOutputStream line = new java.io.ByteArrayOutputStream();
        final StringBuilder content = new StringBuilder();
        int think, answer;
        long last;

        Sse(Resp r, Progress progress) {
            this.r = r;
            this.progress = progress;
            r.streamed = true;
        }

        /** @return true when the stream is over */
        boolean feed(byte[] chunk) throws LlmException {
            for (byte x : chunk) {
                if (x == '\n') {
                    String l = new String(line.toByteArray(), StandardCharsets.UTF_8);
                    line.reset();
                    if (handle(l.endsWith("\r") ? l.substring(0, l.length() - 1) : l)) {
                        return true;
                    }
                } else {
                    if (line.size() >= MAX_LINE) {
                        throw new LlmException("server", "stream line too long");
                    }
                    line.write(x);
                }
            }
            long now = System.nanoTime() / 1_000_000;
            if (now - last >= PROGRESS_MS) {
                last = now;
                progress.update(think, answer, content.toString());
            }
            return false;
        }

        void finish() {
            r.content = content.toString();
            if (r.streamed) {
                progress.update(think, answer, r.content);
            }
        }

        private boolean handle(String l) throws LlmException {
            if (!l.startsWith("data:")) {
                return false;
            }
            String d = l.substring(5).trim();
            if (d.equals("[DONE]")) {
                return true;
            }
            JSONObject c;
            if (!depthOk(d)) {
                return false;
            }
            try {
                c = new JSONObject(d);
            } catch (JSONException e) {
                return false;
            }
            if (c.has("error")) {   // error reported inside the stream
                r.streamed = false;
                r.status = 500;
                r.body = clip(d, 2000);
                return true;
            }
            String m = str(c, "model");
            if (!m.isEmpty()) {
                r.model = m;
            }
            JSONObject usage = c.optJSONObject("usage");
            if (usage != null) {
                r.inTokens = usage.optInt("prompt_tokens", r.inTokens);
                r.outTokens = usage.optInt("completion_tokens", r.outTokens);
            }
            JSONArray choices = c.optJSONArray("choices");
            JSONObject ch = choices != null && choices.length() > 0 ? choices.optJSONObject(0) : null;
            if (ch == null) {
                return false;
            }
            JSONObject delta = ch.optJSONObject("delta");
            if (delta != null) {
                String part = str(delta, "content");
                if (!part.isEmpty()) {
                    content.append(part);
                    answer++;
                }
                if (!str(delta, "reasoning_content").isEmpty() || !str(delta, "reasoning").isEmpty()) {
                    think++;
                }
            }
            String fin = str(ch, "finish_reason");
            if (!fin.isEmpty()) {
                r.finish = fin;
            }
            if (content.length() > MAX_RESPONSE) {
                throw new LlmException("server", "response too large");
            }
            return false;
        }
    }

    /** A string field; "" when missing or JSON null (org.json turns null into "null"). */
    private static String str(JSONObject o, String key) {
        Object v = o.opt(key);
        return v instanceof String ? (String) v : "";
    }

    private static LlmException statusError(Resp r) {
        if (r.status == 401 || r.status == 403) {
            return new LlmException("auth", "HTTP " + r.status, r.status);
        }
        if (r.status == 404) {
            return new LlmException("model", "HTTP 404", 404);
        }
        return new LlmException("server", "HTTP " + r.status, r.status);
    }

    private static void log(Resp r, String detail) {
        ZimbraLog.extensions.warn("%s llm: host=%s status=%d secs=%.1f %s", JtZbrAiExtension.NAME, r.host, r.status,
            r.seconds, detail == null ? "" : detail.replaceAll("[\\p{Cntrl}]", " "));
    }

    /** new JSONObject(text) for constant JSON (Zimbra's org.json throws a checked exception). */
    static JSONObject obj(String json) {
        try {
            return new JSONObject(json);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String clip(String s, int max) {
        return s == null ? "" : s.length() <= max ? s : s.substring(0, max);
    }
}
