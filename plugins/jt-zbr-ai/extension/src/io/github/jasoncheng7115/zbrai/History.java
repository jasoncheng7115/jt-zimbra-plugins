package io.github.jasoncheng7115.zbrai;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import javax.mail.internet.InternetAddress;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.index.SortBy;
import com.zimbra.cs.index.ZimbraQueryResults;
import com.zimbra.cs.mailbox.Folder;
import com.zimbra.cs.mailbox.MailItem;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.Message;
import com.zimbra.cs.mailbox.OperationContext;

/**
 * Correspondence history: has the user exchanged mail with the sender (and a differing Reply-To) outside this
 * conversation? Searches the user's own mailbox only (the account of the session, no shared folders, nothing under
 * Trash or Junk, no drafts) and counts messages received from and sent to each address, with the first and last date
 * and the latest few other conversations. No AI server is involved and nothing leaves the mail server.
 *
 * - The address goes into a Zimbra search only after a strict format check, and every hit is checked again against the
 *   real From / To / Cc, so a search that matches more loosely cannot inflate the numbers.
 * - "Sent" means: in Sent or a folder under it. A delivered message whose From header is the user's own address is
 *   not counted as sent (anyone can write that header).
 * - The lookup is keyed on the From header, which a sender can forge: failed SPF / DKIM / DMARC results of this message
 *   are returned with it, and a message claiming to be from the user but not sent from this mailbox is pointed out.
 * - Bounded: at most MAX_HITS messages per search and TIME_BUDGET_MS per lookup (the result then says "at least").
 */
final class History {

    static final int MAX_HITS = 500;
    static final long TIME_BUDGET_MS = 5000;
    static final int RECENT = 5;            // other conversations listed per address
    static final int MAX_ADDRESSES = 3;     // From + up to two differing Reply-To addresses
    /** Plain addresses only (no quotes, spaces, parentheses or query syntax). */
    static final Pattern ADDRESS = Pattern.compile("^[a-z0-9._%+'=-]{1,64}@[a-z0-9-]{1,63}(?:\\.[a-z0-9-]{1,63}){1,20}$");
    /** Free mail providers: "other senders of the same domain" means nothing there. */
    private static final Set<String> FREEMAIL = Set.of("gmail.com", "googlemail.com", "yahoo.com", "yahoo.com.tw",
        "yahoo.co.jp", "outlook.com", "hotmail.com", "live.com", "msn.com", "icloud.com", "me.com", "aol.com",
        "proton.me", "protonmail.com", "gmx.com", "gmx.net", "mail.com", "qq.com", "163.com", "126.com", "yandex.com",
        "hinet.net", "msa.hinet.net", "docomo.ne.jp", "ezweb.ne.jp", "softbank.ne.jp", "i.softbank.jp");

    private static final int NORMAL = 0, SENT = 1, SKIP = 2;

    private History() {
    }

    /** State of one lookup: the folder kinds seen so far and the time budget. */
    private static final class Run {
        final Mailbox mbox;
        final OperationContext octxt;
        final Map<Integer, Integer> kinds = new HashMap<>();
        final long deadline = System.nanoTime() + TIME_BUDGET_MS * 1_000_000L;

        Run(Mailbox mbox, OperationContext octxt) {
            this.mbox = mbox;
            this.octxt = octxt;
        }

        boolean late() {
            return System.nanoTime() > deadline;
        }

        /** NORMAL, SENT (Sent or below it) or SKIP (Trash, Junk or below them). */
        int kind(int folderId) {
            Integer k = kinds.get(folderId);
            if (k != null) {
                return k;
            }
            int r = NORMAL, f = folderId;
            for (int depth = 0; depth < 64 && f > Mailbox.ID_FOLDER_USER_ROOT; depth++) {
                if (f == Mailbox.ID_FOLDER_TRASH || f == Mailbox.ID_FOLDER_SPAM) {
                    r = SKIP;
                    break;
                }
                if (f == Mailbox.ID_FOLDER_SENT) {
                    r = SENT;
                    break;
                }
                int parent;
                try {
                    Folder fo = mbox.getFolderById(octxt, f);
                    parent = fo.getFolderId();
                } catch (ServiceException e) {
                    break;
                }
                if (parent == f) {
                    break;
                }
                f = parent;
            }
            kinds.put(folderId, r);
            return r;
        }
    }

    static JSONObject run(Account acct, String msgId) throws Exception {
        Message msg = MailReader.message(acct, msgId);
        Run run = new Run(MailboxManager.getInstance().getMailboxByAccount(acct), new OperationContext(acct));
        Set<String> own = Drafts.own(acct);
        int conv = msg.getConversationId();
        javax.mail.internet.MimeMessage mm = msg.getMimeMessage();
        String from = first(mm.getFrom());
        boolean ownFrom = own.contains(from);
        boolean sentByUser = ownFrom && run.kind(msg.getFolderId()) == SENT;

        // whose history: the sender and differing Reply-To addresses; for the user's own sent message, its recipients
        Map<String, String> who = new LinkedHashMap<>();   // address -> role
        if (!sentByUser) {
            if (!from.isEmpty() && !ownFrom) {
                who.put(from, "from");
            }
            for (javax.mail.Address a : nz(Drafts.replyTo(mm))) {
                String r = addr(a);
                if (!r.isEmpty() && !own.contains(r) && who.size() < MAX_ADDRESSES) {
                    who.putIfAbsent(r, "replyTo");
                }
            }
        } else {
            for (javax.mail.Address a : nz(mm.getRecipients(javax.mail.Message.RecipientType.TO))) {
                String r = addr(a);
                if (!r.isEmpty() && !own.contains(r) && who.size() < MAX_ADDRESSES) {
                    who.putIfAbsent(r, "to");
                }
            }
        }

        JSONArray list = new JSONArray();
        String ownDomain = acct.getDomainName() == null ? "" : acct.getDomainName().toLowerCase(Locale.ROOT);
        for (Map.Entry<String, String> e : who.entrySet()) {
            String a = e.getKey();
            JSONObject o = new JSONObject().put("address", a).put("role", e.getValue());
            String domain = a.substring(a.indexOf('@') + 1);
            o.put("ownDomain", domain.equals(ownDomain));
            if (!ADDRESS.matcher(a).matches()) {
                list.put(o.put("unsupported", true));
                continue;
            }
            count(run, a, conv, msg.getId(), o);
            if (!domain.equals(ownDomain) && !FREEMAIL.contains(domain) && "from".equals(e.getValue())) {
                o.put("domain", domainCount(run, domain, a, conv, msg.getId()));
            }
            list.put(o);
        }
        JSONObject out = new JSONObject().put("addresses", list).put("self", who.isEmpty());
        if (!sentByUser) {
            // the history is keyed on the From header: say when this message's sender failed authentication
            JSONObject hdr = new JSONObject()
                .put("authentication_results", header(mm, "Authentication-Results", 1000))
                .put("received_spf", header(mm, "Received-SPF", 400));
            out.put("authFailed", new JSONArray(Rules.authFailures(hdr)));
            out.put("ownFromNotSent", ownFrom);
        }
        return out;
    }

    private static boolean skip(Run run, Message m, int conv, int self) {
        return m.getId() == self || (conv > 0 && m.getConversationId() == conv) || m.isDraft()
            || run.kind(m.getFolderId()) == SKIP;
    }

    /** Messages from and to one address outside the conversation. */
    private static void count(Run run, String a, int conv, int self, JSONObject out) throws Exception {
        String q = "(from:\"" + a + "\" OR to:\"" + a + "\" OR cc:\"" + a + "\") -in:trash -in:junk";
        int received = 0, sent = 0, seen = 0;
        long firstDate = 0, lastDate = 0;
        boolean capped = false;
        Set<Integer> convs = new HashSet<>();
        JSONArray recent = new JSONArray();
        try (ZimbraQueryResults r = run.mbox.index.search(run.octxt, q, EnumSet.of(MailItem.Type.MESSAGE), SortBy.DATE_DESC, 100)) {
            while (r.hasNext()) {
                if (++seen > MAX_HITS || run.late()) {
                    capped = true;
                    break;
                }
                MailItem it = r.getNext().getMailItem();
                if (!(it instanceof Message)) {
                    continue;   // also what is not in this mailbox (shared folders)
                }
                Message m = (Message) it;
                if (skip(run, m, conv, self)) {
                    continue;
                }
                String dir;
                boolean inSent = run.kind(m.getFolderId()) == SENT;
                if (!inSent && a.equals(senderOf(m))) {
                    dir = "in";
                    received++;
                } else if (inSent && sentTo(m, a)) {
                    dir = "out";
                    sent++;
                } else {
                    continue;   // the search matched loosely, a third party copied the address, or a forged own From
                }
                long d = m.getDate();
                firstDate = firstDate == 0 ? d : Math.min(firstDate, d);
                lastDate = Math.max(lastDate, d);
                int c = m.getConversationId() > 0 ? m.getConversationId() : -m.getId();
                if (recent.length() < RECENT && convs.add(c)) {
                    recent.put(new JSONObject().put("date", d).put("dir", dir)
                        .put("subject", MailReader.clip(clean(m.getSubject()), 120)));
                }
            }
        }
        out.put("received", received).put("sent", sent).put("first", firstDate).put("last", lastDate)
            .put("capped", capped).put("recent", recent);
    }

    /** Other senders of the same domain outside the conversation: number of messages and of addresses. */
    private static JSONObject domainCount(Run run, String domain, String a, int conv, int self) throws Exception {
        int messages = 0, seen = 0;
        boolean capped = false;
        Set<String> senders = new HashSet<>();
        String q = "from:\"@" + domain + "\" -in:trash -in:junk";
        try (ZimbraQueryResults r = run.mbox.index.search(run.octxt, q, EnumSet.of(MailItem.Type.MESSAGE), SortBy.DATE_DESC, 100)) {
            while (r.hasNext()) {
                if (++seen > MAX_HITS || run.late()) {
                    capped = true;
                    break;
                }
                MailItem it = r.getNext().getMailItem();
                if (!(it instanceof Message)) {
                    continue;
                }
                Message m = (Message) it;
                if (skip(run, m, conv, self) || run.kind(m.getFolderId()) == SENT) {
                    continue;
                }
                String s = senderOf(m);
                if (s.endsWith("@" + domain) && !s.equals(a)) {
                    messages++;
                    senders.add(s);
                }
            }
        }
        return new JSONObject().put("name", domain).put("messages", messages).put("senders", senders.size())
            .put("capped", capped);
    }

    /** The From address of a stored message (from Zimbra's metadata; the message file is not read). */
    private static String senderOf(Message m) {
        try {
            InternetAddress[] a = InternetAddress.parseHeader(m.getSender() == null ? "" : m.getSender(), false);
            return a.length > 0 ? addr(a[0]) : "";
        } catch (javax.mail.MessagingException e) {
            return "";
        }
    }

    /** To from Zimbra's metadata; Cc and Bcc from the message itself (only called for messages in Sent). */
    private static boolean sentTo(Message m, String a) {
        try {
            for (InternetAddress x : InternetAddress.parseHeader(m.getRecipients() == null ? "" : m.getRecipients(), false)) {
                if (a.equals(addr(x))) {
                    return true;
                }
            }
            javax.mail.internet.MimeMessage mm = m.getMimeMessage();
            for (javax.mail.Message.RecipientType t : new javax.mail.Message.RecipientType[] {
                javax.mail.Message.RecipientType.TO, javax.mail.Message.RecipientType.CC, javax.mail.Message.RecipientType.BCC }) {
                for (javax.mail.Address x : nz(mm.getRecipients(t))) {
                    if (a.equals(addr(x))) {
                        return true;
                    }
                }
            }
        } catch (javax.mail.MessagingException | ServiceException e) {
            return false;
        }
        return false;
    }

    private static String header(javax.mail.internet.MimeMessage mm, String name, int max) {
        try {
            String[] v = mm.getHeader(name);
            if (v == null) {
                return "";
            }
            String s = String.join("\n", v);
            return s.length() > max ? s.substring(0, max) : s;
        } catch (javax.mail.MessagingException e) {
            return "";
        }
    }

    private static javax.mail.Address[] nz(javax.mail.Address[] a) {
        return a == null ? new javax.mail.Address[0] : a;
    }

    private static String first(javax.mail.Address[] a) {
        return a != null && a.length > 0 ? addr(a[0]) : "";
    }

    static String addr(javax.mail.Address a) {
        if (!(a instanceof InternetAddress)) {
            return "";
        }
        String s = ((InternetAddress) a).getAddress();
        return s == null ? "" : MailReader.clip(s.trim().toLowerCase(Locale.ROOT), 254);
    }

    private static String clean(String s) {
        return s == null ? "" : s.replaceAll("[\\p{Cntrl}\\u2028\\u2029]", " ").trim();
    }
}
