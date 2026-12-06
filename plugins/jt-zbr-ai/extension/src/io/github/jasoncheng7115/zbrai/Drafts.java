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
import javax.mail.internet.MimeMessage;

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
 * own addresses); the original is quoted below the text.
 */
final class Drafts {

    private Drafts() {
    }

    static final int MAX_BODY = 20000;

    static int save(Account acct, String itemId, String text, boolean all) throws Exception {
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
        // the original below the reply, quoted
        JSONText q = quote(orig);
        mm.setText(MailReader.clip(text, MAX_BODY).replace("\r", "") + "\n\n" + q.header + "\n" + q.body, StandardCharsets.UTF_8.name());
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

    private static final class JSONText {
        String header, body;
    }

    private static JSONText quote(Message orig) throws Exception {
        org.json.JSONObject ev = MailReader.evidence(orig.getMimeMessage(), orig.getSubject(), 20000);
        StringBuilder b = new StringBuilder();
        String t = ev.optString("text");
        if (ev.has("quoted_history_excerpt")) {
            t = t + "\n\n" + ev.optString("quoted_history_excerpt");
        }
        for (String line : t.split("\n", -1)) {
            b.append("> ").append(line).append('\n');
        }
        JSONText q = new JSONText();
        String who = ev.optString("from_display_name").isEmpty() ? ev.optString("from_address")
            : ev.optString("from_display_name") + " <" + ev.optString("from_address") + ">";
        q.header = "----- Original Message -----\nFrom: " + who + "\nDate: " + ev.optString("date") + "\nSubject: " + ev.optString("subject");
        q.body = b.toString();
        return q;
    }
}
