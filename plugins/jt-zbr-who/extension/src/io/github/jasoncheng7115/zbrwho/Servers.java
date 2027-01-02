package io.github.jasoncheng7115.zbrwho;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.LongSupplier;

/** The servers of this Zimbra, from its directory; asked for once a minute at most. With one server all lists are empty. */
final class Servers {
    /** @param url of the plugin's server-to-server address; "" when it has none */
    record One(String id, String name, String url, String host, boolean mailbox, boolean mta) { }

    interface Source {
        /** the id of this server */
        String own() throws Exception;
        List<One> all() throws Exception;
    }

    private static final long KEEP = 60_000, AGAIN = 30_000;
    private final Source source;
    private final LongSupplier clock;
    private String own = "";
    private List<One> all;
    private long until = Long.MIN_VALUE;
    /** addresses of the mailbox servers, looked up when needed */
    private Set<String> mailboxes;

    Servers(Source source, LongSupplier clock) {
        this.source = source;
        this.clock = clock;
    }

    private synchronized List<One> all() {
        long now = clock.getAsLong();
        if (now >= until) {
            try {
                own = source.own();
                all = new ArrayList<>(source.all());
                all.sort((a, b) -> a.name().compareToIgnoreCase(b.name()));
                mailboxes = null;
                until = now + KEEP;
            } catch (Exception e) {   // the directory does not answer: the list from before, if there is one
                until = now + AGAIN;
            }
        }
        if (all == null) { throw new IllegalStateException("no list of servers"); }
        return all;
    }

    synchronized String own() {
        all();
        return own;
    }

    String ownName() {
        for (One s : all()) { if (s.id().equals(own())) { return s.name(); } }
        return "";
    }

    /** the other mailbox servers */
    List<One> others() {
        List<One> l = new ArrayList<>();
        String me = own();
        for (One s : all()) { if (s.mailbox() && !s.id().equals(me)) { l.add(s); } }
        return l;
    }

    /** servers that send mail and have no mailboxd: no plugin can run there */
    List<String> mtaOnly() {
        List<String> l = new ArrayList<>();
        String me = own();
        for (One s : all()) { if (s.mta() && !s.mailbox() && !s.id().equals(me)) { l.add(s.name()); } }
        return l;
    }

    private static String label(String host) { return host.toLowerCase(Locale.ROOT).replaceFirst("\\..*", ""); }

    /** a line of zimbra.log from another server: the server that collects the logs of all has them, too; @param host as the line has it */
    boolean elsewhere(String host) {
        List<One> l;
        try { l = all(); } catch (IllegalStateException e) { return false; }
        if (l.size() < 2 || host.isEmpty()) { return false; }
        String me = own(), name = label(host);
        boolean found = false;
        for (One s : l) {
            if (!label(s.name()).equals(name) && !label(s.host()).equals(name)) { continue; }
            if (s.id().equals(me)) { return false; }
            found = true;
        }
        return found;
    }

    /**
     * Whether a refused sending in audit.log is found nowhere else: the mail server that asked has no mailboxd. This server
     * and the other mailbox servers have it in their own zimbra.log.
     * @param asker address the question came from
     */
    boolean onlyHere(String asker) {
        try {
            if (asker.isEmpty() || mtaOnly().isEmpty()) { return false; }
            InetAddress a = InetAddress.getByName(asker);   // an address, never a name: nothing is looked up
            if (a.isLoopbackAddress() || NetworkInterface.getByInetAddress(a) != null) { return false; }
        } catch (java.io.IOException | IllegalStateException e) {
            return false;
        }
        return !mailboxes().contains(asker);
    }

    private Set<String> mailboxes() {
        List<One> l = all();
        synchronized (this) { if (mailboxes != null) { return mailboxes; } }
        Set<String> s = new HashSet<>();
        for (One o : l) {
            if (!o.mailbox()) { continue; }
            try {
                for (InetAddress a : InetAddress.getAllByName(o.host())) { s.add(Address.clean(a.getHostAddress().replaceFirst("%.*", ""))); }
            } catch (java.io.IOException e) {
                continue;   // no address: its zimbra.log is read there all the same
            }
        }
        synchronized (this) { mailboxes = s; }
        return s;
    }
}
