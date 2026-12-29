package io.github.jasoncheng7115.zbrwho;

import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Names that audit.log does not have. Zimbra's login page signs in for the browser, so there it says "zclient" (or
 * nothing); for a subscribed calendar (/home/...) and other sign-ins with a password in the request it says nothing.
 * The same request is in mailboxd's access_log with the address and the program: the last one from this address just
 * before, for folders the one that asked for the same folder.
 */
final class Browsers {
    private static final long BEFORE = 15_000, AFTER = 1000;
    private static final String GOOD = "\n";   // in no address: requests that were answered with the folder
    private static final int MAX = 50_000, PER_KEY = 50;
    private static final Pattern LINE = Pattern.compile("^([^\"\\[]{2,600}|\\[[^\"\\]]{2,45}\\]) \\S+ \\S+ \\[([^\\]]{20,40})\\] \"([A-Z]{3,20}) ([^ \"]+) HTTP/[0-9.]+\" (\\d{3}) \\S+ \"[^\"]*\" \"([^\"]*)\"");
    private static final Pattern LOGIN = Pattern.compile("/(?:zimbra/?|service/extension/jt-zbr-(?:2fa|sso)[^?]{0,60})?(?:\\?.*)?");
    private static final Pattern FOLDER = Pattern.compile("/(?:service/)?(?:home|user|dav|principals)/");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd/MMM/yyyy:HH:mm:ss Z", Locale.ENGLISH);

    /** the same program again and again is one thing with a beginning and an end */
    private static final class Seen {
        final String agent;
        long from, to;
        Seen(long time, String agent) { from = to = time; this.agent = agent; }
    }

    private final Map<String, ArrayDeque<Seen>> by = new HashMap<>();
    private final Predicate<String> trusted;
    private int size;

    Browsers(Predicate<String> trusted) { this.trusted = trusted; }

    /** a login page that signs in for somebody else, or a program that audit.log does not name */
    static boolean unknown(Entry e) {
        if (e.ip().isEmpty()) { return false; }
        return e.way() == Entry.Way.WEB ? e.program().isEmpty() || e.program().startsWith("zclient/") : !e.path().isEmpty();
    }

    /** the folder in the address of a request, without what is in it: "/home/anna/Calendar.ics", "/dav/anna/Calendar"; or "" */
    static String folder(String path) {
        path = path.length() > 600 ? path.substring(0, 600) : path;
        Matcher m = FOLDER.matcher(path);
        if (!m.lookingAt()) { return ""; }
        int query = path.indexOf('?'), slash = path.indexOf('/', m.end()), next = slash < 0 ? -1 : path.indexOf('/', slash + 1);
        int end = query < 0 ? path.length() : query;
        return path.substring(0, next >= 0 && next < end ? next : end);
    }

    void line(String l) {
        if (l.length() > AuditLine.MAX || !l.contains("\"POST /") && !l.contains("/home/") && !l.contains("/user/") && !l.contains("/dav/") && !l.contains("/principals/")) { return; }
        Matcher m = LINE.matcher(l);
        if (!m.find()) { return; }
        String folder = folder(m.group(4));
        if (folder.isEmpty() && !(m.group(3).equals("POST") && LOGIN.matcher(m.group(4)).matches())) { return; }
        String ip = Address.client(m.group(1), trusted), agent = Text.clean(m.group(6), 200);
        if (ip.isEmpty()) { return; }
        long time;
        try {
            time = OffsetDateTime.parse(m.group(2), TIME).toInstant().toEpochMilli();
        } catch (RuntimeException e) {
            return;
        }
        if (!folder.isEmpty() && (m.group(5).startsWith("2") || m.group(5).equals("304"))) { seen(ip + folder + GOOD, time, agent.length() < 2 ? "" : agent, 5000); }
        if (agent.length() >= 2) { seen(ip + folder, time, agent, folder.isEmpty() ? -1 : Long.MAX_VALUE); }
    }

    /** @param gap the same program again within this time is one thing; less than 0: never */
    private void seen(String key, long time, String agent, long gap) {
        if (size >= MAX) { by.clear(); size = 0; }
        ArrayDeque<Seen> q = by.computeIfAbsent(key, k -> new ArrayDeque<>());
        Seen last = q.peekLast();
        if (gap >= 0 && last != null && last.agent.equals(agent) && time - last.to <= gap && last.from - time <= gap) {   // a long request is written late
            last.from = Math.min(last.from, time);
            last.to = Math.max(last.to, time);
            return;
        }
        q.addLast(new Seen(time, agent));
        size++;
    }

    /** the entry with its program, or null when there is none (yet) */
    Entry named(Entry e) { return named(e, BEFORE); }

    /** the line of the same sign-in, not one of somebody else a little earlier: access_log has whole seconds */
    Entry sure(Entry e) { return named(e, 2000); }

    /** the program with which the folder asked for was really read, "" without a name; null: refused, or not known (yet) */
    String granted(Entry e) {
        Seen s = find(e.ip() + e.asked() + GOOD, e.time(), 2000);
        return s == null ? null : s.agent;
    }

    private Entry named(Entry e, long before) {
        Seen best = find(e.ip() + e.path(), e.time(), before);
        return best == null ? null : new Entry(e.time(), e.account(), e.way(), e.ip(), best.agent, e.result());
    }

    private Seen find(String key, long time, long before) {
        Seen best = null;
        for (Seen s : by.getOrDefault(key, new ArrayDeque<>())) {
            if (s.to >= time - before && s.from <= time + AFTER && (best == null || s.from >= best.from)) { best = s; }
        }
        return best;
    }

    /** in daily work only the last minutes matter */
    void forget(long before) {
        for (Iterator<ArrayDeque<Seen>> i = by.values().iterator(); i.hasNext();) {
            ArrayDeque<Seen> q = i.next();
            while (!q.isEmpty() && (q.peekFirst().to < before || q.size() > PER_KEY)) { q.removeFirst(); size--; }
            if (q.isEmpty()) { i.remove(); }
        }
    }
}
