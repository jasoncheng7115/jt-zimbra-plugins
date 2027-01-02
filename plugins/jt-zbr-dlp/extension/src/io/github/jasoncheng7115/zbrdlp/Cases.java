package io.github.jasoncheng7115.zbrdlp;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Predicate;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * The cases of this server: one file each, and for waiting ones a copy of the message for those who decide. A case is on
 * the disk before Postfix is told to hold the message.
 */
final class Cases {

    /**
     * open: waits; releasing, deleting: decided, Postfix not yet done; checking: on hold until the AI server has answered; clearing: nothing found, to be
     * sent on; watching: the mail is gone, only a record may come of the check. The others are final.
     */
    static final Set<String> LIVE = Set.of("open", "releasing", "deleting", "checking", "clearing", "watching");
    static final int MAX = 25_000, MAX_LIVE = 5_000, MAX_HISTORY = 50;
    private static final String CHARS = "abcdefghijkmnpqrstuvwxyz23456789";
    private static final SecureRandom RANDOM = new SecureRandom();

    /** What a case is; the object is never changed, {@link #put} replaces it. */
    record Case(String id, String state, long time, long until, String user, String from, Set<String> by, byte[] raw) {
        /** read again each time: thousands of them stay in memory, and as text they are small */
        JSONObject json() {
            try { return new JSONObject(new String(raw, StandardCharsets.UTF_8)); } catch (JSONException e) { throw new IllegalStateException(e); }
        }
        boolean live() { return LIVE.contains(state); }
    }

    private final Path dir, mails;
    private final ConcurrentMap<String, Case> all = new ConcurrentHashMap<>();
    /** whether copies of finished mail stay: null as long as the settings are not known, then nothing is deleted */
    /** whether copies of finished mail stay; UNKNOWN while the settings cannot be read: then nothing is deleted */
    enum Keep { YES, NO, UNKNOWN }

    private final java.util.function.Supplier<Keep> keeps;
    private volatile boolean full;
    private volatile long used;
    static final long FREE = 2L << 30;

    Cases(Path dir) throws IOException { this(dir, () -> Keep.NO); }

    Cases(Path dir, java.util.function.Supplier<Keep> keeps) throws IOException {
        this.keeps = keeps;
        this.dir = make(dir.resolve("cases"));
        this.mails = make(dir.resolve("mails"));
        try (DirectoryStream<Path> d = Files.newDirectoryStream(this.dir)) {
            for (Path p : d) {
                String n = String.valueOf(p.getFileName());
                if (n.endsWith(".new")) { Files.deleteIfExists(p); }
                if (!n.endsWith(".json")) { continue; }
                try {
                    if (Files.size(p) > 4 << 20) { throw new IOException("too large"); }
                    Case c = of(new JSONObject(Files.readString(p)));
                    if (n.equals(c.id + ".json")) { all.put(c.id, c); }
                } catch (JSONException | IOException e) {
                    Files.move(p, p.resolveSibling(n + ".damaged"), StandardCopyOption.REPLACE_EXISTING);
                }
            }
        }
        try (DirectoryStream<Path> d = Files.newDirectoryStream(this.mails)) {
            for (Path p : d) {
                Case c = all.get(String.valueOf(p.getFileName()).replaceFirst("\\.eml$", ""));
                if (c == null) { Files.deleteIfExists(p); }   // those of finished mail: tidy(), when the settings are known
            }
        }
    }

    /** the finished mail that comes now keeps its copy */
    boolean keeps() { return !full && keeps.get() != Keep.NO; }

    /** no more copies for want of space */
    boolean full() { return full; }

    /** bytes of the copies of finished mail */
    long used() { return used; }

    static Path make(Path p) throws IOException {
        Files.createDirectories(p, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        return p;
    }

    static String newId() {
        StringBuilder b = new StringBuilder(20);
        for (int i = 0; i < 20; i++) { b.append(CHARS.charAt(RANDOM.nextInt(CHARS.length()))); }
        return b.toString();
    }

    static Case of(JSONObject o) throws JSONException {
        Set<String> by = new java.util.LinkedHashSet<>();
        JSONArray a = o.optJSONArray("by");
        for (int i = 0; a != null && i < a.length(); i++) { by.add(a.getString(i)); }
        String id = o.getString("id");
        if (!id.matches("[a-z0-9]{20}")) { throw new JSONException("id"); }
        return new Case(id, o.getString("state"), o.getLong("time"), o.optLong("until"), o.optString("user", ""), o.optString("from", ""), java.util.Collections.unmodifiableSet(by), o.toString().getBytes(StandardCharsets.UTF_8));
    }

    int live() { return (int) all.values().stream().filter(Case::live).count(); }

    int count(Predicate<Case> which) { return (int) all.values().stream().filter(which).count(); }

    int size() { return all.size(); }

    Case get(String id) { return id == null ? null : all.get(id); }

    /** newest first */
    List<Case> list(Predicate<Case> which, int max) {
        List<Case> l = new ArrayList<>();
        for (Case c : all.values()) { if (which.test(c)) { l.add(c); } }
        l.sort(Comparator.comparingLong(Case::time).reversed());
        return l.size() > max ? new ArrayList<>(l.subList(0, max)) : l;
    }

    /** @param mail null, or the message to keep a copy of */
    Case put(JSONObject o, Path mail) throws IOException {
        try {
            Case first = of(o);
            if (mail != null) { o.put("sha256", copy(mail, mails.resolve(first.id + ".eml"))); }
            Case c = mail == null ? first : of(o);
            try {
                save(dir.resolve(c.id + ".json"), out -> out.write(c.raw));
            } catch (IOException e) {
                if (!all.containsKey(c.id)) { Files.deleteIfExists(mails.resolve(c.id + ".eml")); }
                throw e;
            }
            all.put(c.id, c);
            if (!c.live() && !keeps()) { Files.deleteIfExists(mails.resolve(c.id + ".eml")); }
            return c;
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** @return the SHA-256 of what was written */
    private static String copy(Path from, Path to) throws IOException {
        try {
            java.security.MessageDigest m = java.security.MessageDigest.getInstance("SHA-256");
            save(to, out -> Files.copy(from, new java.security.DigestOutputStream(out, m)));
            return java.util.HexFormat.of().formatHex(m.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
    }

    /** the next state of a case with a line in its history */
    Case change(Case c, String state, String who, String what, String note) throws IOException {
        try {
            JSONObject o = c.json().put("state", state);
            JSONArray h = o.optJSONArray("history");
            h = h == null ? new JSONArray() : h;
            if (h.length() < MAX_HISTORY) { h.put(new JSONObject().put("time", System.currentTimeMillis()).put("who", who).put("what", what).put("note", Letter.clean(note, 500))); }
            return put(o.put("history", h), null);
        } catch (JSONException e) {
            throw new IOException(e);
        }
    }

    /** nothing was found: no trace of it stays */
    void remove(Case c) throws IOException {
        Files.deleteIfExists(dir.resolve(c.id + ".json"));
        all.remove(c.id);
        Files.deleteIfExists(mails.resolve(c.id + ".eml"));
    }

    int count(String state) { return (int) all.values().stream().filter(c -> c.state.equals(state)).count(); }

    Path mail(Case c) {
        Path p = mails.resolve(c.id + ".eml");
        return c.live() && Files.isRegularFile(p) ? p : null;
    }

    /** the copy of a finished mail, for those who may see all of them */
    Path kept(Case c) {
        Path p = mails.resolve(c.id + ".eml");
        return (c.live() || keeps.get() == Keep.YES) && Files.isRegularFile(p) ? p : null;
    }

    void tidy() throws IOException { tidy(Long.MAX_VALUE); }

    /**
     * Copies without a case, left by a write that failed, and those of finished mail when they are not to stay.
     * @param most bytes of all copies of finished mail. They are evidence: what is there stays, new ones are not kept until there is room again.
     */
    void tidy(long most) throws IOException {
        long old = System.currentTimeMillis() - 3_600_000L, sum = 0;
        Keep keep = keeps.get();
        try (DirectoryStream<Path> d = Files.newDirectoryStream(mails)) {
            for (Path p : d) {
                Case c = all.get(String.valueOf(p.getFileName()).replaceFirst("\\.eml$", ""));
                try {
                    if (c == null ? Files.getLastModifiedTime(p).toMillis() < old : !c.live() && keep == Keep.NO) {
                        Files.deleteIfExists(p);
                    } else if (c != null && !c.live()) {
                        sum += Files.size(p);
                    }
                } catch (java.nio.file.NoSuchFileException e) {   // gone meanwhile
                    continue;
                }
            }
        }
        used = sum;
        full = keep == Keep.YES && (sum >= most || Files.getFileStore(mails).getUsableSpace() < FREE);
    }

    /** old finished cases go; waiting ones never */
    void clean(long before) throws IOException {
        List<Case> done = list(c -> !c.live(), Integer.MAX_VALUE);
        int room = MAX - MAX_LIVE;
        for (int i = 0; i < done.size(); i++) {
            Case c = done.get(i);
            if (c.time < before || i >= room) {
                Files.deleteIfExists(dir.resolve(c.id + ".json"));
                all.remove(c.id);
                Files.deleteIfExists(mails.resolve(c.id + ".eml"));
            }
        }
    }

    interface Writer { void write(OutputStream out) throws IOException; }

    static void save(Path p, Writer w) throws IOException {
        Path t = p.resolveSibling(p.getFileName() + ".new");
        Files.deleteIfExists(t);
        Files.createFile(t, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
        try (FileChannel f = FileChannel.open(t, StandardOpenOption.WRITE); OutputStream out = new java.io.BufferedOutputStream(java.nio.channels.Channels.newOutputStream(f), 65536)) {
            w.write(out);
            out.flush();
            f.force(true);
        } catch (IOException | RuntimeException e) {   // a full disk must not fill up further with every attempt
            Files.deleteIfExists(t);
            throw e;
        }
        Files.move(t, p, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        try (FileChannel d = FileChannel.open(p.resolveSibling(""), StandardOpenOption.READ)) { d.force(true); }
    }

}
