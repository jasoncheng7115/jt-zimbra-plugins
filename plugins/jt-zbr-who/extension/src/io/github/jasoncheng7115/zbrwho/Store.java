package io.github.jasoncheng7115.zbrwho;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Sign-ins added up per hour, account, way, address, program and result. Days (UTC) are folders, accounts are spread over 64
 * files, so the page of one user reads one small file per day. Rows are appended and added up again when read.
 *
 * Who signs in chooses the program and, with many hosts, the address. So the number of rows is limited per account and
 * day, per file, and per answer; failed sign-ins never take the room of the good ones.
 */
final class Store {
    static final int SHARDS = 64, MAX_PROGRAMS = 40, MAX_ROWS = 3000, MAX_READ = 60_000, MAX_SHARED = 500;
    static final String OTHER = "(other)";
    private static final int MAX_QUOTAS = 20_000, MAX_NUMBERS = 400_000;
    private static final long MIN_FREE = 1L << 30, MAX_TOTAL = 4L << 30;
    private static final long HOUR = 3_600_000L;
    private static final DateTimeFormatter DAY = DateTimeFormatter.BASIC_ISO_DATE;

    /** by, folder: another account read a shared folder of this one; empty: a sign-in of the account itself */
    record Key(long hour, String account, Entry.Way way, String ip, String program, Entry.Result result, String by, String folder) {
        Key(long hour, String account, Entry.Way way, String ip, String program, Entry.Result result) { this(hour, account, way, ip, program, result, "", ""); }
    }

    static final class Sum {
        long count, first = Long.MAX_VALUE, last;
        long servers;   // one bit each; only set when records of several servers are added up

        void add(long n, long a, long b) { count += n; first = Math.min(first, a); last = Math.max(last, b); }

        void add(Sum s) { add(s.count, s.first, s.last); servers |= s.servers; }
    }

    private final Path root;
    private final int maxPending;
    private final long maxFile;
    private Map<Key, Sum> pending = new HashMap<>();
    /** the different rows of an account and day, as numbers; the ones not used for the longest time are forgotten first */
    private final Map<String, Quota> quotas = new LinkedHashMap<>(64, 0.75f, true);
    private int numbers;
    private long total, sized;

    private static final class Quota {
        final Set<Long> seen = new HashSet<>();
        int programs, rows;
    }

    private boolean isNew(Quota q, long number) {
        if (!q.seen.add(number)) { return false; }
        numbers++;
        return true;
    }

    private static long number(Object... parts) {
        long h = 1125899906842597L;
        for (Object o : parts) { String s = String.valueOf(o); for (int i = 0; i < s.length(); i++) { h = 31 * h + s.charAt(i); } h = 31 * h + 7; }
        return h;
    }

    private long dropped;
    /** files of a day that were added up before the day was over, with their size after that; forgotten once a day */
    private final Map<Path, Long> packed = new HashMap<>();

    Store(Path root, int maxPending, long maxFile) throws IOException {
        this.root = root;
        this.maxPending = maxPending;
        this.maxFile = maxFile;
        Files.createDirectories(root);
        Files.setPosixFilePermissions(root, PosixFilePermissions.fromString("rwx------"));
    }

    /** @return false: over the limit, only counted */
    synchronized boolean add(Entry e) {
        Key k = key(e);
        Sum s = pending.get(k);
        if (s == null) {
            boolean good = e.result() == Entry.Result.OK;
            if (pending.size() >= (good ? maxPending : maxPending / 2)) { dropped++; return false; }
            pending.put(k, s = new Sum());
        }
        s.add(1, e.time(), e.time());
        return true;
    }

    private Key key(Entry e) {
        long hour = Math.floorDiv(e.time(), HOUR);
        Key k = new Key(hour, e.account(), e.way(), e.ip(), e.program(), e.result(), e.by(), e.folder());
        boolean shared = !e.by().isEmpty();   // counted apart: others never take the room of the account's own ones
        if (pending.containsKey(k)) { return k; }
        Quota q = quotas.computeIfAbsent(day(hour) + " " + (shared ? "shared" : e.result() == Entry.Result.OK) + " " + e.account(), x -> new Quota());
        String program = e.program();
        long p = number("program", program);
        if (!q.seen.contains(p)) {
            if (q.programs < MAX_PROGRAMS) { q.programs++; isNew(q, p); } else { program = OTHER; }
        }
        long row = number(hour, e.way(), e.ip(), program, e.result(), e.by(), e.folder());
        boolean full = !q.seen.contains(row) && q.rows >= (shared ? MAX_SHARED : MAX_ROWS);
        if (!full && isNew(q, row)) { q.rows++; }
        for (Iterator<Quota> i = quotas.values().iterator(); (numbers > MAX_NUMBERS || quotas.size() > MAX_QUOTAS) && quotas.size() > 1;) {
            numbers -= i.next().seen.size();
            i.remove();
        }
        return new Key(hour, e.account(), e.way(), full ? "" : e.ip(), full ? OTHER : program, e.result(), full && shared ? OTHER : e.by(), full ? "" : e.folder());
    }

    /** time to write: the next rows could be over the limit */
    synchronized boolean filling() { return pending.size() > maxPending / 4; }

    synchronized long dropped() { return dropped; }

    /** writes what was added since the last call; on an error the rows not written stay for the next one */
    synchronized void flush() throws IOException {
        Map<Path, List<Map.Entry<Key, Sum>>> files = new HashMap<>();
        for (Map.Entry<Key, Sum> x : pending.entrySet()) {
            files.computeIfAbsent(file(day(x.getKey().hour()), x.getKey().account()), p -> new ArrayList<>()).add(x);
        }
        List<Key> written = new ArrayList<>();
        long free = files.isEmpty() ? MIN_FREE : Files.getFileStore(root).getUsableSpace(), all = files.isEmpty() ? 0 : size();
        try {
            for (Map.Entry<Path, List<Map.Entry<Key, Sum>>> f : files.entrySet()) {
                long size = Files.exists(f.getKey()) ? Files.size(f.getKey()) : 0;
                if (size > maxFile / 4 && size > 2 * packed.getOrDefault(f.getKey(), 0L)) {   // the same rows again and again: add them up
                    compact(f.getKey());
                    size = Files.size(f.getKey());
                    packed.put(f.getKey(), size);
                }
                StringBuilder b = new StringBuilder();
                for (Map.Entry<Key, Sum> x : f.getValue()) {
                    boolean good = x.getKey().result() == Entry.Result.OK;
                    if (free < (good ? MIN_FREE / 4 : MIN_FREE) || all > (good ? MAX_TOTAL : MAX_TOTAL / 2) || size + b.length() > (good ? maxFile : maxFile / 2)) { dropped += x.getValue().count; } else { row(b, x.getKey(), x.getValue()); }
                }
                Files.createDirectories(f.getKey().resolveSibling(""));
                Files.writeString(f.getKey(), b, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                for (Map.Entry<Key, Sum> x : f.getValue()) { written.add(x.getKey()); }
            }
        } finally {
            for (Key k : written) { pending.remove(k); }
        }
    }

    /** bytes of all days, counted once an hour */
    private long size() throws IOException {
        long now = System.nanoTime();
        if (sized != 0 && now - sized < 3_600_000_000_000L) { return total; }
        sized = now;
        try (Stream<Path> w = Files.walk(root, 2)) { total = w.mapToLong(p -> p.toFile().length()).sum(); }
        return total;
    }

    private static void row(StringBuilder b, Key k, Sum s) {
        b.append(k.hour()).append('\t').append(s.count).append('\t').append(s.first).append('\t').append(s.last).append('\t').append(k.way()).append('\t').append(k.result())
            .append('\t').append(k.ip()).append('\t').append(k.account()).append('\t').append(k.program());
        if (!k.by().isEmpty()) { b.append('\t').append(k.by()).append('\t').append(k.folder()); }   // versions before 0.9 leave such rows out
        b.append('\n');
    }

    /**
     * The sums of one account from a time on (whole hours), including what is not written yet. When there are too many, the
     * newest days; good and failed ones are counted apart. The lock is taken for one file at a time.
     */
    Map<Key, Sum> of(String account, long from, long to) throws IOException {
        Map<Key, Sum> out = new HashMap<>();
        int[] room = {MAX_READ, MAX_READ / 3};
        Consumer<Object[]> take = r -> {
            Key k = (Key) r[0];
            Sum s = (Sum) r[1];
            if (!k.account().equals(account) || s.last < from || s.first > to) { return; }
            Sum have = out.get(k);
            if (have == null) {
                if (--room[k.result() == Entry.Result.OK ? 0 : 1] < 0) { return; }
                out.put(k, have = new Sum());
            }
            have.add(s.count, s.first, s.last);
        };
        LocalDate first = day(Math.floorDiv(from, HOUR));
        for (LocalDate d = day(Math.floorDiv(to, HOUR)); !d.isBefore(first) && room[0] > 0; d = d.minusDays(1)) { read(d, Math.floorMod(account.hashCode(), SHARDS), take); }
        return out;
    }

    /** one file and what still has to go there */
    private synchronized void read(LocalDate d, int shard, Consumer<Object[]> take) throws IOException {
        for (Map.Entry<Key, Sum> x : pending.entrySet()) {
            if (Math.floorMod(x.getKey().account().hashCode(), SHARDS) == shard && day(x.getKey().hour()).equals(d)) { take.accept(new Object[] {x.getKey(), x.getValue()}); }
        }
        read(root.resolve(DAY.format(d)).resolve(name(shard)), take);
    }

    /** everything goes: only before the first import starts again */
    synchronized void clear() throws IOException {
        pending.clear();
        quotas.clear();
        numbers = 0;
        sized = 0;
        packed.clear();
        expire(LocalDate.of(9999, 12, 31));
    }

    /** every row of a day, one after the other: for the administrator's pages */
    void day(LocalDate d, Consumer<Object[]> take) throws IOException {
        for (int i = 0; i < SHARDS; i++) { read(d, i, take); }
    }

    private static void read(Path p, Consumer<Object[]> take) throws IOException {
        // a row cut off by a crash or a full disk is skipped, never a reason to show nothing
        try (BufferedReader r = new BufferedReader(new java.io.InputStreamReader(Files.newInputStream(p), StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE)))) {
            for (String l; (l = r.readLine()) != null;) {
                String[] a = l.split("\t", -1);
                if (a.length != 9 && a.length != 11) { continue; }
                try {
                    Sum s = new Sum();
                    s.add(Long.parseLong(a[1]), Long.parseLong(a[2]), Long.parseLong(a[3]));
                    take.accept(new Object[] {new Key(Long.parseLong(a[0]), a[7], Entry.Way.valueOf(a[4]), a[6], a[8], Entry.Result.valueOf(a[5]), a.length == 11 ? a[9] : "", a.length == 11 ? a[10] : ""), s});
                } catch (IllegalArgumentException e) {
                    continue;
                }
            }
        } catch (NoSuchFileException e) {
            return;   // nobody signed in
        }
    }

    /** a finished day: rows with the same key become one */
    synchronized void compact(LocalDate d) throws IOException {
        packed.clear();
        for (int i = 0; i < SHARDS; i++) {
            compact(root.resolve(DAY.format(d)).resolve(name(i)));
        }
    }

    private void compact(Path p) throws IOException {
        if (!Files.exists(p) || Files.size(p) > maxFile + (1 << 20)) { return; }   // larger than ever written: cannot be
        Map<Key, Sum> all = new HashMap<>();
        read(p, r -> { Sum s = (Sum) r[1]; all.computeIfAbsent((Key) r[0], x -> new Sum()).add(s.count, s.first, s.last); });
        StringBuilder b = new StringBuilder();
        for (Map.Entry<Key, Sum> x : all.entrySet()) { row(b, x.getKey(), x.getValue()); }
        Path t = p.resolveSibling(Tail.name(p) + ".new");
        Files.writeString(t, b);
        Files.move(t, p, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    /** whether there are records of any day */
    boolean any() throws IOException {
        try (DirectoryStream<Path> days = Files.newDirectoryStream(root, "[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]")) { return days.iterator().hasNext(); }
    }

    /** removes the days before this one; only folders with the name of a day */
    synchronized int expire(LocalDate keepFrom) throws IOException {
        int n = 0;
        try (DirectoryStream<Path> days = Files.newDirectoryStream(root, "[0-9][0-9][0-9][0-9][0-9][0-9][0-9][0-9]")) {
            for (Path p : days) {
                if (Tail.name(p).compareTo(DAY.format(keepFrom)) >= 0 || !Files.isDirectory(p, java.nio.file.LinkOption.NOFOLLOW_LINKS)) { continue; }
                try (DirectoryStream<Path> files = Files.newDirectoryStream(p, "*.tsv*")) { for (Path f : files) { Files.delete(f); } }
                Files.delete(p);
                n++;
            }
        }
        return n;
    }

    static LocalDate day(long hour) { return Instant.ofEpochMilli(hour * HOUR).atZone(ZoneOffset.UTC).toLocalDate(); }

    private static String name(int shard) { return String.format("%02x.tsv", shard); }

    private Path file(LocalDate d, String account) { return root.resolve(DAY.format(d)).resolve(name(Math.floorMod(account.hashCode(), SHARDS))); }
}
