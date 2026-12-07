package io.github.jasoncheng7115.zbrai;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import javax.mail.Address;
import javax.mail.Message.RecipientType;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeBodyPart;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeMultipart;

import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.MailSender;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.Message;
import com.zimbra.cs.mailbox.OperationContext;
import com.zimbra.cs.mime.ParsedMessage;

/**
 * Saves a reply as a draft in the user's own Drafts folder. Never sends. From is always the user's own primary
 * address; recipients come from the original message (Reply-To or From; with "all" also To and Cc, without the user's
 * own addresses); laid out like a reply of Zimbra's own web client ({@link ReplyFormat}): HTML (with a text version) when
 * the original is HTML or the user writes HTML, the user's reply signature, the original quoted per the user's settings.
 */
final class Drafts {

    private Drafts() {
    }

    static final int MAX_BODY = 20000;

    static int save(Account acct, String itemId, String text, boolean all, String uiLang) throws Exception {
        Message orig = MailReader.message(acct, itemId);
        MimeMessage om = orig.getMimeMessage();
        MimeMessage mm = new MimeMessage(javax.mail.Session.getInstance(new java.util.Properties()));
        String display = acct.getDisplayName();
        mm.setFrom(new InternetAddress(acct.getName(), display == null ? "" : display, "UTF-8"));
        List<Address> to = new ArrayList<>(), cc = new ArrayList<>();
        recipients(acct, om, all, to, cc);
        if (!to.isEmpty()) {
            mm.setRecipients(RecipientType.TO, to.toArray(new Address[0]));
        }
        if (!cc.isEmpty()) {
            mm.setRecipients(RecipientType.CC, cc.toArray(new Address[0]));
        }
        String subject = orig.getSubject() == null ? "" : orig.getSubject();
        mm.setSubject(subject.matches("(?i)^\\s*(re|回覆|答复|返信)\\s*[:：].*") ? subject : "Re: " + subject, "UTF-8");
        // only well-formed <message-id> tokens, cut on token boundaries (the original's folding is not copied)
        String mid = firstId(om.getMessageID());
        if (mid != null) {
            mm.setHeader("In-Reply-To", mid);
            StringBuilder refs = new StringBuilder();
            java.util.regex.Matcher m = MSG_ID.matcher(String.valueOf(om.getHeader("References", " ")));
            List<String> ids = new ArrayList<>();
            while (m.find()) {
                ids.add(m.group());
            }
            ids.add(mid);
            for (int i = Math.max(0, ids.size() - 20); i < ids.size(); i++) {   // the newest 20
                refs.append(refs.length() == 0 ? "" : " ").append(ids.get(i));
            }
            mm.setHeader("References", refs.toString());
        }
        // laid out like a reply of Zimbra's own web client: HTML when the original is HTML or the user writes HTML,
        // the user's reply signature where the signature style puts it, the original quoted as the user's settings say
        String origHtml = MailReader.firstHtml(om, 0);
        Locale loc = locale(acct, uiLang);
        ReplyFormat.Prefs prefs = prefs(acct, origHtml != null, loc);
        ReplyFormat.Quote q = quote(acct, orig, om, prefs.html ? origHtml : null, loc);
        ReplyFormat.Draft d = ReplyFormat.layout(MailReader.clip(text, MAX_BODY).replace("\r", ""), q, prefs);
        if (d.html == null) {
            mm.setText(d.text, StandardCharsets.UTF_8.name());
        } else {
            MimeMultipart alt = new MimeMultipart("alternative");
            MimeBodyPart tp = new MimeBodyPart();
            tp.setText(d.text, StandardCharsets.UTF_8.name());
            MimeBodyPart hp = new MimeBodyPart();
            hp.setText(d.html, StandardCharsets.UTF_8.name(), "html");
            alt.addBodyPart(tp);
            alt.addBodyPart(hp);
            mm.setContent(alt);
        }
        mm.saveChanges();

        Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(acct);
        Message draft = mbox.saveDraft(new OperationContext(acct), new ParsedMessage(mm, false), Mailbox.ID_AUTO_INCREMENT,
            String.valueOf(orig.getId()), MailSender.MSGTYPE_REPLY, null, null, 0);
        Audit.user(acct.getName(), "saved a reply draft " + draft.getId() + " (never sent)");
        return draft.getId();
    }

    /** Recipients of the reply, as the draft will have them (the same rule as Zimbra's own "Reply" / "Reply all"). */
    static void recipients(Account acct, MimeMessage om, boolean all, List<Address> to, List<Address> cc) throws Exception {
        Set<String> seen = new LinkedHashSet<>(own(acct));
        add(to, replyTo(om), seen);
        if (all) {
            add(to, om.getRecipients(RecipientType.TO), seen);
            add(cc, om.getRecipients(RecipientType.CC), seen);
        }
        if (to.isEmpty() && !cc.isEmpty()) {
            to.add(cc.remove(0));
        }
    }

    static Address[] replyTo(MimeMessage om) throws Exception {
        try {
            return om.getHeader("Reply-To") != null ? om.getReplyTo() : om.getFrom();
        } catch (javax.mail.MessagingException e) {   // unparsable Reply-To: answer the sender
            return om.getFrom();
        }
    }

    static Set<String> own(Account acct) {
        Set<String> mine = new LinkedHashSet<>();
        mine.add(acct.getName().toLowerCase(Locale.ROOT));
        for (String a : acct.getMailAlias()) {
            mine.add(a.toLowerCase(Locale.ROOT));
        }
        return mine;
    }

    static List<String> addresses(List<Address> in) {
        List<String> out = new ArrayList<>();
        for (Address a : in) {
            out.add(MailReader.clip(((InternetAddress) a).getAddress(), 254));
        }
        return out;
    }

    private static final java.util.regex.Pattern MSG_ID = java.util.regex.Pattern.compile("<[\\x21-\\x3b\\x3d\\x3f-\\x7e]{1,250}>");

    private static String firstId(String s) {
        java.util.regex.Matcher m = MSG_ID.matcher(s == null ? "" : s);
        return m.find() ? m.group() : null;
    }

    private static void add(List<Address> list, Address[] in, Set<String> seen) {
        for (int i = 0; in != null && i < in.length && list.size() < 50; i++) {
            if (in[i] instanceof InternetAddress) {
                String a = ((InternetAddress) in[i]).getAddress();
                if (a != null && seen.add(a.toLowerCase(Locale.ROOT))) {
                    list.add(in[i]);
                }
            }
        }
    }

    static final String SIG_ID_NONE = "11111111-1111-1111-1111-111111111111";   // Zimbra: "no signature"

    /** The account's language (its preference), else the web client's (zh_TW, en, ja), else the server's. */
    static Locale locale(Account acct, String uiLang) throws Exception {
        String pref = acct.getAttr("zimbraPrefLocale", "");
        String tag = pref != null && pref.matches("[a-z]{2,3}(_[A-Z]{2})?") ? pref
            : uiLang != null && uiLang.matches("zh_TW|en|ja") ? uiLang : null;
        if (tag == null) {
            return acct.getLocale();
        }
        String[] p = tag.split("_");
        return p.length > 1 ? new Locale(p[0], p[1]) : new Locale(p[0]);
    }

    /** The user's settings for a reply (Zimbra attribute names; the same ones the Classic web client reads). */
    static ReplyFormat.Prefs prefs(Account acct, boolean origHtml, Locale loc) throws Exception {
        ReplyFormat.Prefs p = new ReplyFormat.Prefs();
        p.html = acct.getBooleanAttr("zimbraFeatureHtmlComposeEnabled", true)
            && (origHtml || "html".equalsIgnoreCase(acct.getAttr("zimbraPrefComposeFormat", "html")));
        p.include = acct.getAttr("zimbraPrefReplyIncludeOriginalText", "includeBody");
        p.prefixChar = acct.getAttr("zimbraPrefForwardReplyPrefixChar", ">");
        p.outlook = !"internet".equalsIgnoreCase(acct.getAttr("zimbraPrefMailSignatureStyle", "outlook"));
        p.font = acct.getAttr("zimbraPrefHtmlEditorDefaultFontFamily", p.font);
        p.size = acct.getAttr("zimbraPrefHtmlEditorDefaultFontSize", p.size);
        p.color = acct.getAttr("zimbraPrefHtmlEditorDefaultFontColor", p.color);
        p.labels = labels(loc);
        // the signature for replies of the default identity, as Zimbra's reply uses it
        String id = acct.getAttr("zimbraPrefForwardReplySignatureId", "");
        if (acct.getBooleanAttr("zimbraFeatureSignaturesEnabled", true) && id != null && !id.isEmpty() && !SIG_ID_NONE.equals(id)) {
            com.zimbra.cs.account.Signature sig = com.zimbra.cs.account.Provisioning.getInstance()
                .get(acct, com.zimbra.common.account.Key.SignatureBy.id, id);
            if (sig != null) {
                p.sigId = id;
                p.sigText = MailReader.clip(nz(sig.getAttr("zimbraPrefMailSignature")), 20000);
                String h = clean(MailReader.clip(nz(sig.getAttr("zimbraPrefMailSignatureHTML")), 100000), false);
                p.sigHtml = h == null ? "" : h;
            }
        }
        return p;
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /**
     * HTML cleaned by Zimbra's own defanger (the one that cleans every HTML mail it shows): no scripts, event handlers,
     * active links or frames; remote images of the original not loaded (neutered). Null when it cannot be cleaned or
     * something active is still left: then the text is used.
     */
    static String clean(String html, boolean neuterImages) {
        if (html == null || html.trim().isEmpty()) {
            return null;
        }
        try {
            String c = ReplyFormat.bodyOf(com.zimbra.cs.html.DefangFactory.getDefanger("text/html")
                .defang(ReplyFormat.bodyOf(html), neuterImages));
            return c.trim().isEmpty() || ReplyFormat.dangerous(c) ? null : c;
        } catch (Exception | LinkageError e) {
            return null;
        }
    }

    private static ReplyFormat.Quote quote(Account acct, Message orig, MimeMessage om, String origHtml, Locale loc) throws Exception {
        org.json.JSONObject ev = MailReader.evidence(om, orig.getSubject(), 20000);
        ReplyFormat.Quote q = new ReplyFormat.Quote();
        String t = ev.optString("text");
        if (ev.has("quoted_history_excerpt")) {
            t = t + "\n\n" + ev.optString("quoted_history_excerpt");
        }
        q.text = t;
        String quoted = origHtml == null ? null : clean(origHtml, true);
        try {
            q.html = quoted == null ? null : ReplyFormat.withoutRemoteImages(quoted);
            if (ReplyFormat.dangerous(q.html)) {
                q.html = null;
            }
        } catch (RuntimeException e) {
            q.html = null;   // the text is quoted instead
        }
        q.fromName = ev.optString("from_display_name");
        q.fromAddr = ev.optString("from_address");
        q.subject = ev.optString("subject");
        q.to = list(om, RecipientType.TO);
        q.cc = list(om, RecipientType.CC);
        java.util.Date sent = om.getSentDate() != null ? om.getSentDate() : new java.util.Date(orig.getDate());
        java.util.TimeZone tz = com.zimbra.cs.mailbox.calendar.Util.getAccountTimeZone(acct);
        java.text.DateFormat full = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.FULL, java.text.DateFormat.MEDIUM, loc);
        java.text.DateFormat day = java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, loc);
        java.text.DateFormat time = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT, loc);
        for (java.text.DateFormat f : new java.text.DateFormat[] { full, day, time }) {
            f.setTimeZone(tz);
        }
        q.dateFull = full.format(sent);
        q.dateShort = day.format(sent);
        q.timeShort = time.format(sent);
        return q;
    }

    private static String list(MimeMessage om, RecipientType type) {
        StringBuilder b = new StringBuilder();
        try {
            Address[] a = om.getRecipients(type);
            for (int i = 0; a != null && i < a.length && i < 50; i++) {
                if (a[i] instanceof InternetAddress) {
                    b.append(b.length() == 0 ? "" : ", ").append(MailReader.utf8Fix(((InternetAddress) a[i]).toUnicodeString()));
                }
            }
        } catch (Exception e) {
            // unparsable header: left out of the quoted headers
        }
        return MailReader.clip(b.toString(), 2000);
    }

    /** Zimbra's own message bundles of the web client, so the divider and headers read as in a normal reply. */
    private static final java.nio.file.Path MESSAGES = java.nio.file.Path.of("/opt/zimbra/jetty/webapps/zimbra/WEB-INF/classes/messages");
    private static final java.util.Map<String, ReplyFormat.Labels> LABELS = new java.util.concurrent.ConcurrentHashMap<>();

    static ReplyFormat.Labels labels(Locale loc) {
        String tag = loc == null ? "" : loc.toString();
        return LABELS.computeIfAbsent(tag.matches("[a-z]{2,3}(_[A-Z]{2})?") ? tag : "", Drafts::loadLabels);
    }

    private static ReplyFormat.Labels loadLabels(String tag) {
        java.util.Properties zm = bundle("ZmMsg", tag), ajx = bundle("AjxMsg", tag);
        ReplyFormat.Labels l = new ReplyFormat.Labels();
        l.replyPrefix = label(zm, "replyPrefix", l.replyPrefix);
        l.from = label(zm, "from", l.from);
        l.to = label(zm, "to", l.to);
        l.cc = label(zm, "cc", l.cc);
        l.sent = label(zm, "sentAt", l.sent);
        l.subject = label(zm, "subject", l.subject);
        l.origMsg = label(ajx, "origMsg", l.origMsg);
        return l;
    }

    private static String label(java.util.Properties p, String key, String fallback) {
        String v = p.getProperty(key);
        return v == null || v.trim().isEmpty() || v.length() > 200 ? fallback : v.replace("''", "'").trim();
    }

    private static java.util.Properties bundle(String name, String tag) {
        java.util.Properties out = new java.util.Properties();
        List<String> files = new ArrayList<>(List.of(name));
        if (!tag.isEmpty()) {
            String lang = tag.split("_")[0];
            files.add(name + "_" + lang);
            if (!lang.equals(tag)) {
                files.add(name + "_" + tag);
            }
        }
        for (String f : files) {   // the most specific one wins
            java.nio.file.Path path = MESSAGES.resolve(f + ".properties");
            if (java.nio.file.Files.isRegularFile(path)) {
                try (java.io.InputStream in = java.nio.file.Files.newInputStream(path)) {
                    java.util.Properties p = new java.util.Properties();
                    p.load(in);
                    out.putAll(p);
                } catch (java.io.IOException | IllegalArgumentException e) {
                    // the English texts are used
                }
            }
        }
        return out;
    }
}
