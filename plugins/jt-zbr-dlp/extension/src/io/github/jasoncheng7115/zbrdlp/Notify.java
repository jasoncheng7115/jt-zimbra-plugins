package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.account.Key;
import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.httpclient.URLUtil;
import com.zimbra.cs.util.JMSession;
import java.io.IOException;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Date;
import java.util.Properties;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import javax.mail.Message;
import javax.mail.MessagingException;
import javax.mail.Session;
import javax.mail.Transport;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeMessage;

/** Mails to the sender and to the approvers. Without a return address, so that no answer and no error comes back or is checked. */
final class Notify {

    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS, new LinkedBlockingQueue<>(2000), r -> {
        Thread t = new Thread(r, "jt-zbr-dlp-notice");
        t.setDaemon(true);
        return t;
    });

    void stop() { worker.shutdownNow(); }

    /** @param what held, refused, approved, rejected, withdrawn or expired */
    void sender(Cases.Case c, String what, String note) {
        if (what.equals("withdrawn")) { return; }   // the sender did it
        later(c, c.user().isEmpty() ? c.from() : c.user(), "to_sender_" + what, note, true);
    }

    /** only that something waits: the subject and what was found are on the page */
    void approvers(Cases.Case c, boolean again) { for (String id : c.by()) { later(c, id, again ? "to_approver_again" : "to_approver", "", false); } }

    /** a mail that nobody can approve: the administrators */
    void lone(Cases.Case c) {
        run("case " + c.id(), () -> {
            for (Account a : People.admins()) {
                Properties t = texts(a);
                StringBuilder b = new StringBuilder(t.getProperty("to_admin_lone")).append("\n\n");
                line(b, t, "sender", c.json().optString("userName").isEmpty() ? c.json().optString("fromName") : c.json().optString("userName"));
                line(b, t, "caseNumber", c.id());
                line(b, t, "until", DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(c.until())));
                post(a, t, t.getProperty("to_admin_lone_subject"), b.append('\n').append(t.getProperty("to_admin_where")).append('\n').toString());
            }
        });
    }

    /** the settings name people who cannot approve any more */
    void gaps(java.util.List<Gaps.Gap> l, java.util.Set<String> last) {
        run("settings", () -> {
            java.util.Map<String, Account> to = new java.util.LinkedHashMap<>();
            for (Account a : People.admins()) { to.put(a.getId(), a); }
            for (String id : last) { if (to.size() < 20 && People.byId(id) != null) { to.put(id, People.byId(id)); } }
            for (Account a : to.values()) {
                Properties t = texts(a);
                StringBuilder b = new StringBuilder(t.getProperty("to_admin_gaps")).append("\n\n");
                for (Gaps.Gap g : l) { b.append("- ").append(t.getProperty("gap_" + g.where())).append(t.getProperty("colon")).append(g.name().equals("*") ? "" : g.name() + "  ").append(t.getProperty("gap_why_" + g.why())).append('\n'); }
                post(a, t, t.getProperty("to_admin_gaps_subject"), b.append('\n').append(t.getProperty("to_admin_where")).append('\n').toString());
            }
        });
    }

    private interface Job { void run() throws Exception; }

    private static Properties texts(Account a) throws IOException { return Page.texts(Page.language(a.getAttr(ZAttrProvisioning.A_zimbraPrefLocale, ""))); }

    private void run(String what, Job j) {
        try {
            worker.execute(() -> {
                try { j.run(); } catch (Exception e) { JtZbrDlpExtension.log("notice not sent, " + what, e); }
            });
        } catch (RejectedExecutionException e) {
            JtZbrDlpExtension.log("notice not sent, " + what, e);
        }
    }

    private void later(Cases.Case c, String account, String key, String note, boolean own) {
        if (account.isEmpty()) { return; }
        try {
            worker.execute(() -> {
                try {
                    send(c, account, key, note, own);
                } catch (Exception e) {
                    JtZbrDlpExtension.log("notice not sent, case " + c.id(), e);
                }
            });
        } catch (RejectedExecutionException e) {
            JtZbrDlpExtension.log("notice not sent, case " + c.id(), e);
        }
    }

    private static void send(Cases.Case c, String account, String key, String note, boolean own) throws ServiceException, MessagingException, IOException {
        Provisioning prov = Provisioning.getInstance();
        Account a = prov.get(Key.AccountBy.id, account);
        if (a == null) { return; }
        Properties t = Page.texts(Page.language(a.getAttr(ZAttrProvisioning.A_zimbraPrefLocale, "")));
        ZoneId zone;
        try { zone = ZoneId.of(a.getAttr(ZAttrProvisioning.A_zimbraPrefTimeZoneId, "")); } catch (java.time.DateTimeException e) { zone = ZoneId.systemDefault(); }
        DateTimeFormatter f = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone);
        String link = URLUtil.getPublicURLForDomain(prov.getLocalServer(), prov.getDomain(a), "/service/extension/" + JtZbrDlpExtension.PRODUCT + "/", true) + "?case=" + c.id() + "&server=" + c.json().optString("server");
        StringBuilder b = new StringBuilder(t.getProperty(key)).append("\n\n");
        String who = c.json().optString("userName").isEmpty() ? c.json().optString("fromName") : c.json().optString("userName");
        if (own) { line(b, t, "subject", c.json().optString("subject")); } else { line(b, t, "sender", who); }
        line(b, t, "recipients", t.getProperty("n_outside").replace("{n}", String.valueOf(c.json().optInt("toCount"))));
        line(b, t, "sentAt", f.format(Instant.ofEpochMilli(c.time())));
        if (c.until() > 0 && (key.endsWith("held") || !own)) { line(b, t, "until", f.format(Instant.ofEpochMilli(c.until()))); }
        if (!note.isBlank()) { line(b, t, "note", Letter.clean(note, 500)); }
        b.append('\n').append(link).append("\n\n").append(t.getProperty("mail_foot")).append('\n');

        post(a, t, t.getProperty(key + "_subject"), b.toString());
    }

    private static void post(Account a, Properties t, String subject, String text) throws ServiceException, MessagingException, IOException {
        Provisioning prov = Provisioning.getInstance();
        Session base = JMSession.getSmtpSession(prov.getDomain(a));
        Properties p = new Properties();
        p.putAll(base.getProperties());
        p.setProperty("mail.smtp.from", "<>");
        p.setProperty("mail.smtps.from", "<>");
        for (String k : new String[] {"mail.smtp.", "mail.smtps."}) {
            p.setProperty(k + "connectiontimeout", "10000");
            p.setProperty(k + "timeout", "30000");
        }
        MimeMessage m = new MimeMessage(Session.getInstance(p));
        m.setFrom(new InternetAddress("postmaster" + a.getName().substring(a.getName().indexOf('@')), t.getProperty("label"), "UTF-8"));
        m.setRecipient(Message.RecipientType.TO, new InternetAddress(a.getName()));
        m.setSubject(subject, "UTF-8");
        m.setText(text, "UTF-8");
        m.setHeader("Auto-Submitted", "auto-generated");
        m.setSentDate(new Date());
        m.saveChanges();
        Transport.send(m);
    }

    private static void line(StringBuilder b, Properties t, String key, String value) { b.append(t.getProperty(key)).append(t.getProperty("colon")).append(value).append('\n'); }
}
