package io.github.jasoncheng7115.zbrwho;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.function.IntSupplier;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.StreamSupport;

import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;

/** One thread: reads the logs every few seconds, writes every half minute, tidies up once a day. */
final class Collector implements Runnable {
    private static final long EVERY = 5000, WRITE = 30_000;
    private final Path audit, state;
    private final Store store;
    private final Tail auditTail, mailTail;
    private final Path mail;
    private final Predicate<String> trusted, onlyHere, elsewhere;
    private final String domain;
    private final IntSupplier keepDays;
    private final ZoneId zone = ZoneId.systemDefault();
    private final Thread thread = new Thread(this, "jt-zbr-who-collector");
    private volatile boolean stop;
    volatile long lastRead, since;
    volatile boolean auditOk, mailOk;
    volatile String error = "";
    private String tidied = "";
    private final Browsers browsers;
    private final java.util.ArrayDeque<Waiting> waiting = new java.util.ArrayDeque<>();
    /** sign-ins to the folder of another account: until access_log says whether it was given */
    private final java.util.ArrayDeque<Waiting> shares = new java.util.ArrayDeque<>();
    private Path accessFile;
    private Tail accessTail;
    private long looked;
    private boolean imported, again, past;
    /** the day of the last line read from audit.log, as it is in the names of its files */
    private String day = "";
    /** 2: sources behind a proxy and the programs of subscribed calendars; what is older is read once more from the logs */
    private static final int FORMAT = 2;
    private int tries;

    /**
     * @param onlyHere a refused sending in audit.log, by the address of the mail server that asked: whether no zimbra.log has it
     * @param elsewhere a line of zimbra.log, by its host: whether another server records it
     */
    Collector(Path audit, Path mail, Path state, Store store, Predicate<String> trusted, String domain, IntSupplier keepDays, Predicate<String> onlyHere, Predicate<String> elsewhere) {
        this.audit = audit;
        this.mail = mail;
        this.state = state;
        this.store = store;
        this.trusted = trusted;
        this.onlyHere = onlyHere;
        this.elsewhere = elsewhere;
        browsers = new Browsers(trusted);
        this.domain = domain;
        this.keepDays = keepDays;
        auditTail = new Tail(audit, 8 << 20);
        mailTail = new Tail(mail, 8 << 20);
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
    }

    void start() { thread.start(); }

    void stop() {
        stop = true;
        thread.interrupt();
        try { thread.join(5000); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private void takeAudit(String line) {
        if (line.length() > 23 && line.charAt(4) == '-' && line.charAt(10) == ' ' && (day.isEmpty() || !line.startsWith(day))) { String d = line.substring(0, 10); if (d.matches("\\d{4}-\\d\\d-\\d\\d")) { day = d; } }
        Entry e = AuditLine.parse(line, zone, trusted);
        // the servers' own tools sign in to the administration port all the time, without an address
        if (e == null || e.way() == Entry.Way.ADMIN && e.ip().isEmpty()) { return; }
        if (e.way() == Entry.Way.SMTP && e.result() != Entry.Result.OK && mailOk && !onlyHere.test(AuditLine.asker(line, trusted))) { return; }   // comes from the mail log, here or of the mail server that asked
        if (Shared.of(e, domain) != null) { if (past) { share(e); } else if (shares.size() < 2000) { shares.addLast(new Waiting(e, System.currentTimeMillis())); } }
        if (Browsers.unknown(e)) {
            if (!past && waiting.size() < 2000) { waiting.addLast(new Waiting(e, System.currentTimeMillis())); return; }   // its line comes a moment later
            Entry n = browsers.named(e);
            if (n != null) { e = n; }
        }
        store.add(e);
        if (past && store.filling()) {   // the days before: much at once
            try { store.flush(); } catch (IOException x) { throw new java.io.UncheckedIOException(x); }
        }
    }

    /** @return whether the folder was really read; then its owner gets a record of it */
    private boolean share(Entry e) {
        String program = browsers.granted(e);
        if (program == null) { return false; }
        Entry s = Shared.of(new Entry(e.time(), e.account(), e.way(), e.ip(), program.isEmpty() ? e.program() : program, e.result(), "", e.asked()), domain);
        if (s != null) { store.add(s); }
        return true;
    }

    private record Waiting(Entry entry, long since) { }

    /** entries of the login page: with the browser of the same moment; after a while with one of a little earlier, or without */
    private void settle(long patience) {
        long now = System.currentTimeMillis();
        for (int i = waiting.size(); i > 0; i--) {
            Waiting w = waiting.removeFirst();
            boolean late = now - w.since() >= patience;
            Entry n = late ? browsers.named(w.entry()) : now - w.since() >= EVERY - 1000 ? browsers.sure(w.entry()) : null;
            if (n != null || late) { store.add(n == null ? w.entry() : n); } else { waiting.addLast(w); }
        }
    }

    private void settleShares(long patience) {
        long now = System.currentTimeMillis();
        for (int i = shares.size(); i > 0; i--) {
            Waiting w = shares.removeFirst();
            if (!share(w.entry()) && now - w.since() < patience) { shares.addLast(w); }
        }
    }

    /** access_log has the day in its name */
    private void access() throws IOException {
        long now = System.currentTimeMillis();
        if (accessTail == null || now - looked > 60_000) {
            looked = now;
            Path newest = null;
            try (DirectoryStream<Path> d = Files.newDirectoryStream(audit.resolveSibling(""), "access_log.????-??-??")) {
                for (Path p : d) { if (newest == null || p.compareTo(newest) > 0) { newest = p; } }
            }
            if (newest == null) { return; }
            if (!newest.equals(accessFile)) {
                if (accessTail != null) { while (!stop && accessTail.read(browsers::line)) { } }
                boolean first = accessTail == null;
                accessFile = newest;
                accessTail = new Tail(newest, 8 << 20);
                if (first) { accessTail.at = Math.max(0, Files.size(newest) - (1 << 20)); }   // sign-ins of the last minutes
            }
        }
        while (!stop && accessTail.read(browsers::line)) { }
        browsers.forget(now - 600_000);
    }

    private void takeMail(String line) {
        Entry e = MailLine.parse(line, zone, System.currentTimeMillis(), domain);
        // the server that collects the logs of all: the others have their own lines themselves
        if (e != null && !elsewhere.test(MailLine.host(line))) { store.add(e); }
    }

    @Override
    public void run() {
        long written = 0;
        boolean first = true;
        try {
            load();
        } catch (IOException | JSONException e) {
            ZimbraLog.extensions.warn("%s: state not readable, going on from the present end of the logs", JtZbrWhoExtension.PRODUCT, e);
            present();
        }
        while (!stop) {
            boolean more = false;
            try {
                mailOk = Files.isReadable(mail);
                if (!imported || first && !day.isEmpty() && !day.equals(auditTail.day())) {
                    past = true;
                    try { if (!imported) { earlier(); } else { missed(); } } finally { past = false; }
                }
                first = false;
                if (stop) { break; }   // today's log belongs to the import too
                more = auditTail.read(this::takeAudit);
                auditOk = true;
                try {
                    access();
                } catch (IOException e) {   // names of browsers only; a log can be deleted at any time
                    accessTail = null;
                    accessFile = null;
                }
                settle(30_000);
                settleShares(60_000);
                if (mailOk) { more |= mailTail.read(this::takeMail); }
                lastRead = System.currentTimeMillis();
                if (more || lastRead - written >= WRITE) {
                    written = lastRead;
                    save();
                    tidy();
                }
                error = "";
            } catch (IOException | RuntimeException | JSONException | OutOfMemoryError | StackOverflowError e) {
                if (error.isEmpty()) { ZimbraLog.extensions.warn("%s: reading the logs failed", JtZbrWhoExtension.PRODUCT, e); }   // once, not every five seconds
                error = e.getClass().getSimpleName();
                auditOk = Files.isReadable(audit);
                more = false;
            }
            if (!more) {
                try { Thread.sleep(EVERY); } catch (InterruptedException e) { break; }
            }
        }
        Thread.interrupted();   // it would close the files
        settle(0);
        settleShares(0);
        try { save(); } catch (IOException | JSONException e) { ZimbraLog.extensions.warn("%s: last records not written", JtZbrWhoExtension.PRODUCT, e); }
    }

    /**
     * The first start: the days that are still there, oldest first. Interrupted, it starts from nothing again, so nothing
     * counts twice; after three times it is left out. A file that cannot be read is left out, not a reason to stop.
     */
    private void earlier() throws IOException, JSONException {
        if (tries > 0 || again) {
            again = false;
            store.clear();
            auditTail.start();
            mailTail.start();
        }
        if (++tries > 3) {
            ZimbraLog.extensions.warn("%s: the import of the earlier days did not finish three times, left out", JtZbrWhoExtension.PRODUCT);
            imported();
            return;
        }
        save();
        String name = Tail.name(audit);
        List<Path> old;
        try (DirectoryStream<Path> d = Files.newDirectoryStream(audit.resolveSibling(""), name + ".????-??-??*")) {
            old = StreamSupport.stream(d.spliterator(), false).sorted().collect(Collectors.toList());
        }
        LocalDate from = LocalDate.now().minusDays(keepDays.getAsInt());
        try (DirectoryStream<Path> d = Files.newDirectoryStream(audit.resolveSibling(""), "access_log.????-??-??")) {
            for (Path p : d) { if (!stop && p.toString().compareTo(p.resolveSibling("access_log." + from.minusDays(1)).toString()) >= 0) { whole(p, 0, browsers::line); } }
        }
        for (Path p : old) {
            String day = Tail.name(p).substring(name.length() + 1).substring(0, 10);
            if (stop) { return; }
            if (day.compareTo(from.toString()) < 0) { continue; }
            whole(p, 0, this::takeAudit);
            store.flush();
        }
        if (stop) { return; }
        // refused sign-ins for sending: from the mail log of today only; its name says nothing about the day
        imported();
    }

    /** after a longer stop: what is left of the day read last, and the days since, whose files may be packed already */
    private void missed() throws IOException, JSONException {
        String last = day, name = Tail.name(audit);
        long at = auditTail.at;
        List<Path> old;
        try (DirectoryStream<Path> d = Files.newDirectoryStream(audit.resolveSibling(""), name + ".????-??-??*")) {
            old = StreamSupport.stream(d.spliterator(), false).filter(p -> Tail.name(p).substring(name.length() + 1).substring(0, 10).compareTo(last) >= 0).sorted().collect(Collectors.toList());
        }
        try (DirectoryStream<Path> d = Files.newDirectoryStream(audit.resolveSibling(""), "access_log.????-??-??")) {
            for (Path p : d) { if (!stop && Tail.name(p).compareTo("access_log." + last) >= 0) { whole(p, 0, browsers::line); } }
        }
        for (Path p : old) {
            if (stop) { return; }
            String d = Tail.name(p).substring(name.length() + 1).substring(0, 10);
            long from = d.equals(last) ? at : 0;
            if (from < 0) { continue; }
            day = d;
            auditTail.at = -1;   // this day is done: interrupted, a part may be missing, but nothing counts twice
            save();
            whole(p, from, this::takeAudit);
        }
        fresh();
        save();
    }

    /** today's file from its beginning */
    private void fresh() {
        auditTail.start();
        day = "";
    }

    /** without a usable state nobody knows what was counted already: go on from now, and keep the records there are */
    private void present() {
        imported = true;
        again = false;
        since = System.currentTimeMillis();
        try {
            auditTail.end();
            if (Files.isReadable(mail)) { mailTail.end(); }
        } catch (IOException e) {
            ZimbraLog.extensions.warn("%s: the logs cannot be read", JtZbrWhoExtension.PRODUCT, e);
        }
    }

    private void imported() throws IOException, JSONException {
        fresh();
        imported = true;
        since = System.currentTimeMillis();
        save();
    }

    private void whole(Path p, long from, java.util.function.Consumer<String> line) {
        try {
            Tail.whole(p, from, l -> { if (!stop) { line.accept(l); } });
        } catch (IOException | RuntimeException e) {
            ZimbraLog.extensions.warn("%s: %s not read to its end", JtZbrWhoExtension.PRODUCT, Tail.name(p), e);
        }
    }

    private void load() throws IOException, JSONException {
        if (!Files.exists(state)) {
            if (store.any()) { throw new IOException("no state, but records"); }
            return;
        }
        JSONObject o = new JSONObject(Files.readString(state));
        again = o.optInt("format", 1) < FORMAT;
        imported = o.optBoolean("imported") && !again;
        tries = again ? 0 : o.optInt("tries");
        since = o.optLong("since");
        day = o.optString("day", "");
        auditTail.inode = o.optString("audit", "");
        auditTail.at = o.optLong("auditAt");
        mailTail.inode = o.optString("mail", "");
        mailTail.at = o.optLong("mailAt");
    }

    private void save() throws IOException, JSONException {
        store.flush();
        JSONObject o = new JSONObject().put("format", FORMAT).put("imported", imported).put("tries", tries).put("since", since).put("day", day).put("audit", auditTail.inode).put("auditAt", auditTail.at).put("mail", mailTail.inode).put("mailAt", mailTail.at);
        Path t = state.resolveSibling(Tail.name(state) + ".new");
        try (java.nio.channels.FileChannel c = java.nio.channels.FileChannel.open(t, java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.WRITE, java.nio.file.StandardOpenOption.TRUNCATE_EXISTING)) {
            java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(o.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            while (b.hasRemaining()) { c.write(b); }
            c.force(true);   // an empty file after a power failure would be a lost state
        }
        Files.move(t, state, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    private void tidy() throws IOException {
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        if (tidied.equals(today.toString())) { return; }
        store.compact(today.minusDays(1));
        store.expire(today.minusDays(keepDays.getAsInt()));
        tidied = today.toString();
    }
}
