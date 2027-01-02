package io.github.jasoncheng7115.zbrwho;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A line of Zimbra's audit.log. Accounts and user agents in it are chosen by the client. Zimbra writes every ';' inside
 * a value twice, so only a single one ends a value: that tells its own text from what a client sent. Nothing here
 * backtracks over a long line.
 */
final class AuditLine {
    /** of a longer line the beginning and the end are kept, with CUT between them: both hold what counts */
    static final int HEAD = 16384, TAIL = 8192;
    static final int MAX = 8192;   // lines of other logs
    static final char CUT = '\u0001';
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss,SSS", Locale.ROOT);
    private static final Pattern PHONE = Pattern.compile("^(.{0,300}?) ?devip=([0-9a-fA-F.:]{2,45}) ZPZB/");
    private static final String TWICE = "\u0002";   // no name of a field
    private static final String MARK = "] security - cmd=";

    private AuditLine() { }

    /** @param trusted whether an address may speak for others (a proxy or the Z-Push host); @return null: not a sign-in */
    static Entry parse(String line, ZoneId zone, Predicate<String> trusted) {
        if (line.length() < 40 || line.length() > HEAD + TAIL + 1) { return null; }
        int m = mark(line), c = m < 0 ? -1 : context(line, m, trusted);
        if (c < 0) { return null; }
        boolean doubt = c == line.indexOf("] [") && doubt(line, c, m, trusted);
        long time;
        try {
            time = LocalDateTime.parse(line.substring(0, 23), TIME).atZone(zone).toInstant().toEpochMilli();
        } catch (RuntimeException e) {
            return null;
        }
        String message = line.substring(m + MARK.length());
        boolean delegate = message.startsWith("DelegateAuth;");
        if (!delegate && !message.startsWith("Auth;")) { return null; }
        Map<String, String> say = fields(message.substring(message.indexOf(';') + 1)), context = fields(line.substring(c + 3, m));
        String account = Text.clean(say.getOrDefault(delegate ? "accountName" : "account", ""), 256);
        if (account.isEmpty()) { return null; }
        String agent = context.getOrDefault("ua", ""), ip = context.getOrDefault("oip", ""), connection = context.getOrDefault("ip", "");
        String[] request = request(line.substring(0, c));
        ip = Address.client(ip, trusted);
        if (doubt) { ip = connection = ""; }   // two readings: then nobody knows the source
        if (ip.isEmpty()) { ip = Address.clean(connection); }
        String protocol = say.getOrDefault("protocol", "");
        Entry.Way way;
        if (delegate) {
            way = Entry.Way.ADMIN;
        } else {
            way = switch (protocol) {
                case "soap" -> request[0].equals("smtp") ? Entry.Way.SMTP   // postfix asks over the administration port
                    : request[1].startsWith("/service/admin/soap") ? Entry.Way.ADMIN : Entry.Way.WEB;
                case "imap" -> Entry.Way.IMAP;
                case "pop3" -> Entry.Way.POP3;
                case "zsync" -> Entry.Way.PHONE;
                case "http_basic", "http_dav" -> Entry.Way.DAV;
                default -> Entry.Way.OTHER;
            };
        }
        if (way == Entry.Way.WEB) {
            Matcher p = PHONE.matcher(agent);
            if (p.find()) {
                way = Entry.Way.PHONE;
                String device = Address.clean(p.group(2));
                if (!device.isEmpty() && (ip.isEmpty() || trusted.test(ip))) { ip = device; }
                agent = p.group(1);
            }
        }
        // the connection comes from postfix: without an address of the client the source is unknown, not the mail server
        if (way == Entry.Way.SMTP && !context.containsKey("oip")) { ip = ""; }
        String error = say.get("error");
        Entry.Result r = error == null ? Entry.Result.OK
            : error.contains("invalid password") || error.contains("account not found") ? Entry.Result.BAD_PASSWORD : Entry.Result.REFUSED;
        return new Entry(time, account.toLowerCase(Locale.ROOT), way, ip, Text.clean(agent, 200), r,
            way == Entry.Way.DAV && agent.isEmpty() ? Browsers.folder(request[1]) : "", way == Entry.Way.DAV && r == Entry.Result.OK ? Browsers.folder(request[1]) : "");
    }

    /** the address the connection came from, "" when it is not clear: for a sending, the mail server that asked */
    static String asker(String line, Predicate<String> trusted) {
        int m = mark(line), c = m < 0 ? -1 : context(line, m, trusted);
        return c < 0 || doubt(line, c, m, trusted) ? "" : Address.clean(fields(line.substring(c + 3, m)).getOrDefault("ip", ""));
    }

    /**
     * Where Zimbra's own "] security - cmd=" begins: the last one after a single ';' (an even number of them belongs to a
     * value; what a client can put in front of the context, in the address of its request, comes earlier).
     */
    private static int mark(String line) {
        int found = -1, unsure = -1, bare = -1;
        for (int m = line.indexOf(MARK); m >= 0; m = line.indexOf(MARK, m + 1)) {
            int n = m;
            while (n > 0 && line.charAt(n - 1) == ';') { n--; }
            if (n > 0 && line.charAt(n - 1) == CUT) { unsure = m; } else if ((m - n) % 2 != 0) { found = m; } else if (line.startsWith("] [", m - 3)) { bare = m; }
        }
        return found >= 0 ? found : unsure >= 0 ? unsure : bare;   // bare: no context at all
    }

    /**
     * The "] [" in front of the context. The name of the thread holds the address of the request and is written as it
     * came, so it could contain one too; so could a user agent. Zimbra's own context has every field once.
     */
    private static int context(String line, int mark, Predicate<String> trusted) {
        int first = line.indexOf("] [");
        if (first < 0 || first >= mark) { return -1; }
        int looked = 0;
        for (int c = line.lastIndexOf("] [", mark - 1); c > first && looked < 50; c = line.lastIndexOf("] [", c - 1), looked++) {
            Map<String, String> f = fields(line.substring(c + 3, mark));
            if (f.containsKey("ua") && address(f, trusted)) { return c; }
        }
        return first;
    }

    private static boolean address(Map<String, String> f, Predicate<String> trusted) {
        return !f.containsKey(TWICE) && !(Address.client(f.getOrDefault("oip", ""), trusted) + Address.clean(f.getOrDefault("ip", ""))).isEmpty();
    }

    /** whether something later could be the real context as well: a request without a user agent, or a user agent made to look so */
    private static boolean doubt(String line, int from, int mark, Predicate<String> trusted) {
        int looked = 0;
        for (int c = line.lastIndexOf("] [", mark - 1); c > from && looked < 50; c = line.lastIndexOf("] [", c - 1), looked++) {
            if (address(fields(line.substring(c + 3, mark)), trusted)) { return true; }
        }
        return false;
    }

    /** "a=1;b=2;" with ";;" for a ';' in a value */
    static Map<String, String> fields(String s) {
        Map<String, String> out = new HashMap<>();
        StringBuilder b = new StringBuilder();
        for (int i = 0; i <= s.length(); i++) {
            char x = i < s.length() ? s.charAt(i) : ';';
            if (x == ';' && i + 1 < s.length() && s.charAt(i + 1) == ';') {
                b.append(';');
                i++;
            } else if (x == ';') {
                int eq = b.indexOf("=");
                if (eq > 0 && out.putIfAbsent(b.substring(0, eq).trim(), b.substring(eq + 1)) != null) { out.put(TWICE, ""); }
                b.setLength(0);
            } else {
                b.append(x);
            }
        }
        return out;
    }

    /** the name of the thread holds the address of the request: "[qtp1-23:https://host/path"; @return scheme and path */
    private static String[] request(String front) {
        int open = front.indexOf('['), at = open < 0 ? -1 : front.indexOf("://", open);
        if (at < 0) { return new String[] {"", ""}; }
        int path = front.indexOf('/', at + 3);
        return new String[] {front.substring(front.lastIndexOf(':', at - 1) + 1, at), path < 0 ? "" : front.substring(path)};
    }
}
