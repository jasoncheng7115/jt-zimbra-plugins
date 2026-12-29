package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.account.Key;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Group;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Questions to Zimbra's directory: who is one of ours, who is in a list, who approves. */
final class People {

    private static final int MAX_MEMBERS = 20_000, MAX_APPROVERS = 50;
    private static final long MAX_NANOS = 15_000_000_000L;   // Postfix waits 30 seconds
    /** stands for recipients nobody could look at: treated like somebody outside */
    static final String UNKNOWN = "(...)";
    private static volatile java.util.Map<String, String> addresses = java.util.Map.of();
    private static volatile long addressesAt;

    private People() { }

    static Account account(String address) throws ServiceException {
        if (address == null || address.isEmpty()) { return null; }
        return Provisioning.getInstance().get(Key.AccountBy.name, address);
    }

    static boolean ours(String address) throws ServiceException {
        int at = address.lastIndexOf('@');
        if (at < 0) { return true; }   // Postfix adds the own domain
        Domain d = Provisioning.getInstance().get(Key.DomainBy.name, address.substring(at + 1));
        return d != null;
    }

    /** the recipients that end up outside: also members of lists and the forwarding addresses of accounts */
    static List<String> outside(Collection<String> to) throws ServiceException {
        Set<String> seen = new HashSet<>(), out = new LinkedHashSet<>();
        Deque<String> todo = new ArrayDeque<>(to);
        long end = System.nanoTime() + MAX_NANOS;
        int asked = 0;
        while (!todo.isEmpty()) {
            String a = todo.poll().trim().toLowerCase(Locale.ROOT);
            if (a.isEmpty() || !seen.add(a)) { continue; }
            if (!ours(a)) {
                out.add(a);
                continue;
            }
            if (++asked > MAX_MEMBERS || System.nanoTime() - end > 0) {   // the rest may contain anybody
                out.add(UNKNOWN);
                break;
            }
            Account x = account(a);
            if (x != null) {
                Collections.addAll(todo, x.getMultiAttr(ZAttrProvisioning.A_zimbraMailForwardingAddress));
                String own = x.getAttr(ZAttrProvisioning.A_zimbraPrefMailForwardingAddress, "");
                if (x.getBooleanAttr(ZAttrProvisioning.A_zimbraFeatureMailForwardingEnabled, false)) { Collections.addAll(todo, own.split("[,\\s]+")); }
                continue;
            }
            Group g = Provisioning.getInstance().getGroup(Key.DistributionListBy.name, a);
            if (g != null) { todo.addAll(g.getAllMembersSet()); }
        }
        return new ArrayList<>(out);
    }

    /** whether this account (or address without an account) is meant by an entry: *, a domain, an address, a list */
    static boolean fits(Account a, String address, String entry) {
        if (Rules.fits(address, entry)) { return true; }
        if (a == null) { return false; }
        if (Rules.fits(a.getName().toLowerCase(Locale.ROOT), entry)) { return true; }
        if (entry.indexOf('@') < 0) { return false; }
        for (String alias : a.getMailAlias()) { if (alias.equalsIgnoreCase(entry)) { return true; } }
        try {
            Group g = Provisioning.getInstance().getGroup(Key.DistributionListBy.name, entry);
            return g != null && (Provisioning.getInstance().inACLGroup(a, g.getId()) || g.getAllMembersSet().stream().anyMatch(m -> m.equalsIgnoreCase(a.getName())));
        } catch (ServiceException e) {
            JtZbrDlpExtension.log("list " + entry + " not readable", e);
            return false;
        }
    }

    record Approvers(Set<String> ids, boolean may) { }

    /** the first line that fits decides; nobody approves the own mail */
    static Approvers approvers(Settings s, Account user, Account from, String envelope) throws ServiceException {
        Account who = user != null ? user : from;
        String address = user != null ? user.getName() : envelope;   // who signed in cannot choose the line by writing another address
        for (Settings.Route r : s.routes) {
            if (r.who().stream().noneMatch(e -> fits(who, address, e))) { continue; }
            Set<String> ids = resolve(r.by(), user, from);
            if (!ids.isEmpty()) { return new Approvers(ids, r.may()); }
            break;
        }
        return new Approvers(resolve(s.fallback.by(), user, from), s.fallback.may());
    }

    private static Set<String> resolve(List<String> by, Account user, Account from) throws ServiceException {
        Set<String> ids = new LinkedHashSet<>();
        for (String b : by) {
            Account a = account(b);
            if (a != null) {
                add(ids, a, user, from);
                continue;
            }
            Group g = Provisioning.getInstance().getGroup(Key.DistributionListBy.name, b);
            if (g == null) { continue; }
            for (String m : g.getAllMembersSet()) {
                if (ids.size() >= MAX_APPROVERS) { break; }
                add(ids, account(m), user, from);
            }
        }
        return ids;
    }

    private static void add(Set<String> ids, Account a, Account user, Account from) {
        if (a == null || !"active".equals(a.getAttr(ZAttrProvisioning.A_zimbraAccountStatus, "")) || ids.size() >= MAX_APPROVERS) { return; }
        if (user != null && a.getId().equals(user.getId()) || from != null && a.getId().equals(from.getId())) { return; }
        ids.add(a.getId());
    }

    /** the server a mail server calls itself (postfix macro j), or null */
    static Server server(String host) throws ServiceException {
        for (Server s : Provisioning.getInstance().getAllServers()) {
            if (s.getName().equalsIgnoreCase(host) || host.equalsIgnoreCase(s.getAttr("zimbraMtaMyHostname", "")) || host.equalsIgnoreCase(s.getAttr(ZAttrProvisioning.A_zimbraServiceHostname, ""))) { return s; }
        }
        return null;
    }

    static boolean loopback(String ip) { return ip.startsWith("127.") || ip.equals("::1") || ip.equals("0:0:0:0:0:0:0:1"); }

    /** addresses of all servers of this Zimbra; asked again after five minutes */
    static Set<String> servers() { return known().keySet(); }

    /** the server with this address, or an empty name */
    static String at(InetAddress a) { return known().getOrDefault(a.getHostAddress().toLowerCase(Locale.ROOT), ""); }

    private static java.util.Map<String, String> known() {
        long now = System.currentTimeMillis();
        if (now - addressesAt > 300_000) {
            addressesAt = now;
            java.util.Map<String, String> s = new java.util.HashMap<>();
            try {
                for (Server x : Provisioning.getInstance().getAllServers()) {
                    try {
                        for (InetAddress i : InetAddress.getAllByName(x.getAttr(ZAttrProvisioning.A_zimbraServiceHostname, x.getName()))) { s.put(i.getHostAddress().toLowerCase(Locale.ROOT), x.getName()); }
                    } catch (UnknownHostException e) {
                        JtZbrDlpExtension.log("address of " + x.getName() + " not found", null);
                    }
                }
                addresses = s;
            } catch (ServiceException e) {
                JtZbrDlpExtension.log("servers not readable", e);
            }
        }
        return addresses;
    }

    /** a mailbox server sends what the web client and phones hand in; it names the account in a header */
    static boolean mailbox(String client) { return loopback(client) || servers().contains(client); }

    static String name(String id) {
        try {
            Account a = id.isEmpty() ? null : Provisioning.getInstance().get(Key.AccountBy.id, id);
            return a == null ? "" : a.getName();
        } catch (ServiceException e) {
            return "";
        }
    }
}
