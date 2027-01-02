package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.account.Key;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Group;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.SearchDirectoryOptions;
import com.zimbra.cs.account.Server;
import com.zimbra.cs.ldap.ZLdapFilterFactory;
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

    private static final int MAX_MEMBERS = 20_000, MAX_APPROVERS = 50, MAX_LOOKED = 2000, MAX_SHOWN = 100;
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
        Set<String> line = Set.of(), last = usable(s.fallback.by());
        boolean may = false;
        for (Settings.Route r : s.routes) {
            if (r.who().stream().noneMatch(e -> fits(who, address, e))) { continue; }
            line = usable(r.by());
            may = r.may();
            break;
        }
        String u = user == null ? "" : user.getId(), f = from == null ? "" : from.getId();
        Set<String> ids = Gaps.pick(line, last, u, f);
        boolean own = !Gaps.pick(line, Set.of(), u, f).isEmpty();
        return new Approvers(ids, own ? may : s.fallback.may());
    }

    /** the accounts an entry means that can sign in; @param why none: missing, inactive, or nobody in the list */
    record Found(String why, Set<String> ids) { }

    static Found look(String entry) throws ServiceException {
        Account a = account(entry);
        if (a != null) { return active(a) ? new Found("", Set.of(a.getId())) : new Found("inactive", Set.of()); }
        Group g = Provisioning.getInstance().getGroup(Key.DistributionListBy.name, entry);
        if (g == null) { return new Found("missing", Set.of()); }
        Set<String> ids = new LinkedHashSet<>(), seen = new HashSet<>();
        Deque<String> todo = new ArrayDeque<>(g.getAllMembersSet());
        seen.add(g.getName().toLowerCase(Locale.ROOT));
        while (!todo.isEmpty() && ids.size() < MAX_APPROVERS && seen.size() < MAX_LOOKED) {
            String m = todo.poll().trim().toLowerCase(Locale.ROOT);
            if (m.isEmpty() || !seen.add(m)) { continue; }
            Account x = account(m);
            if (x != null) {
                if (active(x)) { ids.add(x.getId()); }
                continue;
            }
            Group in = Provisioning.getInstance().getGroup(Key.DistributionListBy.name, m);   // a list in a list
            if (in != null) { todo.addAll(in.getAllMembersSet()); }
        }
        return new Found(ids.isEmpty() ? "nobody" : "", ids);
    }

    static Set<String> usable(List<String> entries) throws ServiceException {
        Set<String> ids = new LinkedHashSet<>();
        for (String e : entries) {
            for (String id : look(e).ids()) { if (ids.size() < MAX_APPROVERS) { ids.add(id); } }
        }
        return ids;
    }

    /** the status of the domain counts, too; a lockout after wrong passwords passes by itself */
    private static boolean active(Account a) {
        String s = a.getAccountStatus(Provisioning.getInstance());
        return "active".equals(s) || "lockout".equals(s);
    }

    static Account byId(String id) throws ServiceException { return id.isEmpty() ? null : Provisioning.getInstance().get(Key.AccountBy.id, id); }

    /** whether one of them can still sign in */
    static boolean any(Set<String> ids) throws ServiceException {
        for (String id : ids) {
            Account a = byId(id);
            if (a != null && active(a)) { return true; }
        }
        return false;
    }

    /** a sender in a rule or a line: an address of one of our domains that nobody has */
    static String sender(String entry) throws ServiceException {
        if (entry.equals("*")) { return ""; }
        if (entry.indexOf('@') < 0) { return Provisioning.getInstance().get(Key.DomainBy.name, entry) == null ? "foreign" : ""; }
        return ours(entry) && account(entry) == null && Provisioning.getInstance().getGroup(Key.DistributionListBy.name, entry) == null ? "missing" : "";
    }

    static List<Account> admins() throws ServiceException {
        List<Account> l = new ArrayList<>();
        for (Account a : Provisioning.getInstance().getAllAdminAccounts()) { if (active(a) && a.isIsAdminAccount() && l.size() < 10) { l.add(a); } }
        return l;
    }

    record Name(String name, String display, String kind) { }

    /** for a filter of the directory (RFC 4515); what LdapUtil makes of these signs is refused by the library that reads the filter */
    static String plainText(String q) {
        StringBuilder b = new StringBuilder();
        for (char c : q.toCharArray()) { if ("\\*()".indexOf(c) >= 0 || c < ' ') { b.append(String.format("\\%02x", (int) c)); } else { b.append(c); } }
        return b.toString();
    }

    /** accounts and lists with this text in an address or a name, for senders domains, too; those that begin with it first */
    static List<Name> find(String text, boolean domains, int most) throws ServiceException {
        String q = text.trim().toLowerCase(Locale.ROOT), e = plainText(q);
        List<Name> l = new ArrayList<>();
        if (q.isEmpty() || q.length() > 100) { return l; }
        if (domains && q.indexOf('@') < 0) { for (Domain d : Provisioning.getInstance().getAllDomains()) { if (d.getName().contains(q) && l.size() < 5) { l.add(new Name(d.getName(), "", "domain")); } } }
        for (String f : new String[] {"(|(mail=" + e + "*)(displayName=" + e + "*)(cn=" + e + "*))", "(|(mail=*" + e + "*)(displayName=*" + e + "*)(cn=*" + e + "*))"}) {
            if (l.size() >= most) { break; }
            SearchDirectoryOptions o = new SearchDirectoryOptions();
            o.setTypes(SearchDirectoryOptions.ObjectType.accounts, SearchDirectoryOptions.ObjectType.distributionlists, SearchDirectoryOptions.ObjectType.dynamicgroups);
            o.setFilterString(ZLdapFilterFactory.FilterId.ADMIN_SEARCH, "(&(!(zimbraIsSystemAccount=TRUE))(!(zimbraIsSystemResource=TRUE))" + f + ")");
            o.setMaxResults(MAX_SHOWN);
            List<Name> some = new ArrayList<>();
            try {
                Provisioning.getInstance().searchDirectory(o, x -> { if (some.size() < MAX_SHOWN) { some.add(new Name(x.getName(), x.getAttr(ZAttrProvisioning.A_displayName, ""), x instanceof Account ? "account" : "list")); } });
            } catch (ServiceException x) {
                if (!AccountServiceException.TOO_MANY_SEARCH_RESULTS.equals(x.getCode())) { throw x; }   // what was found so far is shown; more letters find the rest
            }
            some.sort(java.util.Comparator.comparing((Name n) -> !n.name.startsWith(q)).thenComparing(Name::name));
            for (Name n : some) { if (l.size() < most && l.stream().noneMatch(y -> y.name.equals(n.name))) { l.add(n); } }
        }
        return l;
    }

    /** the server a mail server calls itself (postfix macro j), or null */
    static Server server(String host) throws ServiceException {
        for (Server s : Provisioning.getInstance().getAllServers()) {
            if (s.getName().equalsIgnoreCase(host) || host.equalsIgnoreCase(s.getAttr("zimbraMtaMyHostname", "")) || host.equalsIgnoreCase(s.getAttr(ZAttrProvisioning.A_zimbraServiceHostname, ""))) { return s; }
        }
        return null;
    }

    /** an address of digits in one spelling, never a name (that would ask the DNS); empty when it is none */
    static String plain(String ip) {
        if (!ip.matches("\\d{1,3}(\\.\\d{1,3}){3}|[0-9a-fA-F:]{2,39}|::[fF]{4}:\\d{1,3}(\\.\\d{1,3}){3}") || ip.indexOf('.') < 0 && ip.indexOf(':') < 0) { return ""; }
        try {
            return InetAddress.getByName(ip).getHostAddress().toLowerCase(Locale.ROOT);
        } catch (UnknownHostException e) {
            return "";
        }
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
