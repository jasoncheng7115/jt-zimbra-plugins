package io.github.jasoncheng7115.zbrwho;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Somebody signs in with an own account to read the folder of another one: "/home/anna/Calendar.ics" with the password of
 * Ben. audit.log has it under Ben only; Anna sees here who it was. The address of Ben's computer is not for Anna.
 */
final class Shared {
    private static final Pattern FOLDER = Pattern.compile("^/(?:service/)?(home|user|dav)/([^/?]{1,400})(?:/([^/?]{0,400}))?");
    private static final Pattern ID = Pattern.compile("[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}");

    private Shared() { }

    /** the entry for the owner of the folder, or null: the own folder, or none */
    static Entry of(Entry e, String domain) {
        if (e.way() != Entry.Way.DAV || e.result() != Entry.Result.OK || e.asked().isEmpty()) { return null; }
        Matcher m = FOLDER.matcher(e.asked());
        if (!m.find()) { return null; }
        String owner = Text.clean(decode(m.group(2)), 256).toLowerCase(Locale.ROOT), folder = m.group(3) == null ? "" : Text.clean(decode(m.group(3)), 80);
        if (owner.isEmpty() || owner.equals("~") || ID.matcher(owner).matches()) { return null; }
        if (owner.indexOf('@') < 0) { owner = owner + "@" + domain; }
        if (owner.equals(e.account()) || m.group(1).equals("dav") && folder.isEmpty()) { return null; }
        return new Entry(e.time(), owner, e.way(), "", e.program(), e.result(), "", "", e.account(), folder.replaceFirst("(?i)\\.(?:ics|ifb|csv|vcf|json|xml|zip|tgz|rss|atom|html)$", ""));
    }

    /** a '+' stays: this is no form */
    private static String decode(String s) {
        try { return URLDecoder.decode(s.replace("+", "%2B"), StandardCharsets.UTF_8); } catch (IllegalArgumentException e) { return s; }
    }
}
