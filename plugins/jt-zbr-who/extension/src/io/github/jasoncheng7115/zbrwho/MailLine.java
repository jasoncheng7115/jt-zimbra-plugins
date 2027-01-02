package io.github.jasoncheng7115.zbrwho;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.temporal.ChronoField;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A line of /var/log/zimbra.log: a refused sign-in for sending, written by postfix. The good ones are in audit.log, with the
 * address of the client; the refused ones are not always there.
 */
final class MailLine {
    private static final Pattern OLD = Pattern.compile("^([A-Z][a-z]{2}) +(\\d{1,2}) (\\d\\d:\\d\\d:\\d\\d) \\S+ (.*)$");
    private static final Pattern NEW = Pattern.compile("^(\\d{4}-\\d\\d-\\d\\dT[0-9:.]{8,18}(?:Z|[+-]\\d\\d:\\d\\d)) \\S+ (.*)$");
    // the client's own host name (from DNS) stands in front of [address]; it has no brackets
    private static final Pattern BAD = Pattern.compile("^postfix/[a-z/]{0,40}smtpd\\[\\d+\\]: warning: [^\\[\\]\\s]*\\[([0-9A-Fa-f:.]+)\\]: SASL \\S+ authentication failed:(.*)$");
    private static final String USER = ", sasl_username=";

    private MailLine() { }

    /** @param now for the year, which the classic time stamp does not have; @param domain added to names without one */
    static Entry parse(String line, ZoneId zone, long now, String domain) {
        if (line.length() > AuditLine.MAX || !line.contains(": SASL ")) { return null; }
        long time;
        String rest;
        try {
            Matcher m = OLD.matcher(line);
            if (m.matches()) {
                int year = java.time.Instant.ofEpochMilli(now).atZone(zone).getYear();
                time = at(year, m, zone);
                if (time > now + 86_400_000L) { time = at(year - 1, m, zone); }   // December read in January
                rest = m.group(4);
            } else {
                m = NEW.matcher(line);
                if (!m.matches()) { return null; }
                time = OffsetDateTime.parse(m.group(1)).toInstant().toEpochMilli();
                rest = m.group(2);
            }
        } catch (RuntimeException e) {
            return null;
        }
        Matcher m = BAD.matcher(rest);
        if (!m.find()) { return null; }
        String more = m.group(2);
        int at = more.lastIndexOf(USER), end = at < 0 ? 0 : more.indexOf(' ', at + USER.length());
        String name = at < 0 ? "" : more.substring(at + USER.length(), end < 0 ? more.length() : end);
        name = Text.clean(name, 256).toLowerCase(Locale.ROOT);
        if (!name.isEmpty() && name.indexOf('@') < 0 && !domain.isEmpty()) { name += "@" + domain; }
        return new Entry(time, name, Entry.Way.SMTP, Address.clean(m.group(1)), "", Entry.Result.BAD_PASSWORD);
    }

    /** the server that wrote the line, "" when it does not say */
    static String host(String line) {
        Matcher m = HOST.matcher(line);
        return m.find() ? m.group(1) : "";
    }

    private static final Pattern HOST = Pattern.compile("^(?:[A-Z][a-z]{2} +\\d{1,2} \\d\\d:\\d\\d:\\d\\d|\\d{4}-\\d\\d-\\d\\dT[0-9:.Z+-]{8,30}) (\\S{1,255}) ");
    private static final DateTimeFormatter MONTH = new DateTimeFormatterBuilder().appendPattern("MMM d HH:mm:ss yyyy").parseDefaulting(ChronoField.NANO_OF_SECOND, 0).toFormatter(Locale.ENGLISH);

    private static long at(int year, Matcher m, ZoneId zone) {
        return LocalDateTime.parse(m.group(1) + " " + m.group(2) + " " + m.group(3) + " " + year, MONTH).atZone(zone).toInstant().toEpochMilli();
    }
}
