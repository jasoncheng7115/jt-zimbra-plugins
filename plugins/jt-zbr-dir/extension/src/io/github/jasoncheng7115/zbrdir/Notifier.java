package io.github.jasoncheng7115.zbrdir;

import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingDeque;
import java.util.concurrent.atomic.AtomicBoolean;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Provisioning;

/**
 * Mail notices (SPEC 7.4 to the person, 9.3 to the alert recipients), sent with Zimbra's own SMTP settings.
 *
 * Callers only queue (cheap, never blocking). Two queues with their own hourly budgets, so floods of the less
 * important kind (failure summaries, expiry reminders) never crowd out signs of a stolen password or alerts.
 * Sending runs on its own daemon thread with short SMTP timeouts and a time budget per run, and stops at the first
 * SMTP failure: the sync thread never waits for mail. Everything is bounded (queues, per-person and per-hour
 * counts, the failure counters, the alert table); no recursion; plain text bodies; only encoded subjects.
 */
final class Notifier {

    /** The day's expiry notices are still to be done (the step failed). */
    private static volatile boolean expiryDue;
    /** The alert-mail table as last written (used while state.json cannot be read). */
    private static volatile JSONObject alertMailMem;

    static final int ALERT_MAX = 50;                   // queue: alerts (their own, so nothing else can fill it)
    static final int ALERT_PER_HOUR = 200;             // alert messages (each recipient counts)
    static final int HIGH_MAX = 200;                   // queue: new password, new network
    static final int LOW_MAX = 300;                    // queue: failure summaries, expiry reminders
    static final int HIGH_PER_HOUR = 200;              // messages (each alert recipient counts)
    static final int LOW_PER_HOUR = 100;
    static final int FAIL_SUMMARIES_PER_HOUR = 50;     // more targeted people than this: one alert instead
    static final int PER_PERSON_DAY = 10;
    static final int MAX_OWNERS = 50_000;
    static final int FAIL_MAIL_MIN = 10;               // failed guesses in an hour before the person is told
    static final long FAIL_MAIL_GAP = 6 * 3_600_000L;  // at most one such mail per person in 6 hours
    static final long ALERT_GAP = 3_600_000L;          // the same alert at most once an hour, also across clear and return
    static final long RESOLVED_QUIET = 10 * 60_000L;   // "resolved" only after the alert has been gone this long
    static final long SEND_BUDGET_MS = 120_000L;       // per sending run
    static final int EXPIRY_NOTICE_DAYS = 14;

    /** One queued mail: to an account (by zimbraId) or to the alert recipients (accountId null). */
    private static final class Mail {
        final String accountId;
        final String key;
        final String[] args;
        final String mustBeName; // failure summaries: the account must still have this name (renames)
        boolean charged;         // counted against the budgets once, however often it is retried
        int tries;               // temporary failures so far (at most MAX_TRIES)
        long notBefore;          // after a temporary failure: not tried again before this (1, 2, 4 ... 60 minutes)
        List<String> rcpts;      // alerts: the recipients when sending began (a settings change mid-way skips nobody)
        final long created = System.currentTimeMillis();
        int next;                // alerts: the next recipient (after an SMTP error part way through)

        Mail(String accountId, String key, String mustBeName, String... args) {
            this.accountId = accountId;
            this.key = key;
            this.mustBeName = mustBeName;
            this.args = args;
        }

        boolean high() {
            return !"failures".equals(key) && !"expiring".equals(key);
        }

        LinkedBlockingDeque<Mail> queue() {
            return accountId == null ? ALERTS : high() ? HIGH : LOW;
        }
    }

    private static final LinkedBlockingDeque<Mail> ALERTS = new LinkedBlockingDeque<>(ALERT_MAX);
    private static final LinkedBlockingDeque<Mail> HIGH = new LinkedBlockingDeque<>(HIGH_MAX);
    private static final LinkedBlockingDeque<Mail> LOW = new LinkedBlockingDeque<>(LOW_MAX);
    private static final Map<String, Integer> PER_PERSON = new HashMap<>();
    private static final Map<String, int[]> FAILS = new HashMap<>();          // owner -> count this hour
    private static final Map<String, Set<String>> FAIL_IPS = new HashMap<>(); // owner -> up to 5 addresses
    private static final Map<String, String> FAIL_NAME = new HashMap<>();     // owner -> the name that was tried
    private static final Map<String, Long> FAIL_SENT = new HashMap<>();       // owner -> last failure mail
    private static String day = "";
    private static long hour;
    private static int alertThisHour;
    private static int highThisHour;
    private static int lowThisHour;
    private static int droppedThisHour;

    private static final ExecutorService SENDER = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "jt-zbr-dir-mail");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicBoolean SENDING = new AtomicBoolean();

    private Notifier() {
    }

    private static boolean enqueue(Mail m) {
        if (!m.queue().offerLast(m)) {
            dropped();
            return false;
        }
        return true;
    }

    private static synchronized void dropped() {
        Stats.inc("mail_dropped", 1);
        droppedThisHour++;
    }

    // ---- what happens (called from request and sync threads; never blocks) ----

    /** A new address-book password was created (SPEC 7.4). */
    static void credCreated(String accountId, String device, String ip) {
        if (Settings.get().notifyUsers()) {
            enqueue(new Mail(accountId, "cred_created", null, Util.logSafe(device, 64), Util.logSafe(ip, 64), now()));
        }
    }

    /** A gateway event: first use from a new network, or a failed guess against a password holder. */
    static void gatewayEvent(JSONObject ev) {
        try {
            if (!Settings.get().notifyUsers()) {
                return;
            }
            String n = ev.optString("event");
            JSONObject f = ev.optJSONObject("f");
            if (f == null) {
                return;
            }
            if ("cred_new_ip".equals(n)) {
                String cred = f.optString("cred");
                String owner = Creds.accountOf(cred);
                if (owner != null) {
                    // The device name comes from our own records, never from the gateway's event.
                    enqueue(new Mail(owner, "cred_new_ip", null, Util.logSafe(Creds.deviceOf(cred), 64), Util.logSafe(f.optString("ip"), 64),
                        time(ev.optLong("ts", System.currentTimeMillis()))));
                }
            } else if ("auth_fail".equals(n)) {
                String name = f.optString("account").toLowerCase(Locale.ROOT);
                String owner = Creds.ownerOf("", name);
                if (owner != null) {
                    failure(owner, name, Util.logSafe(f.optString("ip"), 64));
                }
            }
        } catch (RuntimeException e) {
            // a notice is never worth a failed event
        }
    }

    private static synchronized void failure(String owner, String name, String ip) {
        if (!FAILS.containsKey(owner) && FAILS.size() >= MAX_OWNERS) {
            return;
        }
        FAILS.computeIfAbsent(owner, k -> new int[1])[0]++;
        FAIL_NAME.putIfAbsent(owner, Util.logSafe(name, 256));
        Set<String> ips = FAIL_IPS.computeIfAbsent(owner, k -> new LinkedHashSet<>());
        if (ips.size() < 5) {
            ips.add(ip);
        }
    }

    // ---- the sync thread (never waits for SMTP) ----

    /** Called every sync cycle: hourly failure summaries, daily expiry notices, alert mails; then starts sending. */
    static void tick() {
        try {
            long h = System.currentTimeMillis() / 3_600_000L;
            List<Mail> fails = new ArrayList<>();
            int targeted = 0;
            int dropped = 0;
            boolean newDay = false;
            synchronized (Notifier.class) {
                if (h != hour) {
                    hour = h;
                    dropped = droppedThisHour;
                    highThisHour = 0;
                    alertThisHour = 0;
                    lowThisHour = 0;
                    droppedThisHour = 0;
                    long now = System.currentTimeMillis();
                    for (Map.Entry<String, int[]> e : FAILS.entrySet()) {
                        String owner = e.getKey();
                        if (e.getValue()[0] >= FAIL_MAIL_MIN && now - FAIL_SENT.getOrDefault(owner, 0L) > FAIL_MAIL_GAP) {
                            targeted++;
                            if (fails.size() < FAIL_SUMMARIES_PER_HOUR) {
                                FAIL_SENT.put(owner, now);
                                fails.add(new Mail(owner, "failures", FAIL_NAME.get(owner), String.valueOf(e.getValue()[0]),
                                    String.join(", ", FAIL_IPS.getOrDefault(owner, new LinkedHashSet<>()))));
                            }
                        }
                    }
                    FAILS.clear();
                    FAIL_IPS.clear();
                    FAIL_NAME.clear();
                    FAIL_SENT.entrySet().removeIf(x -> now - x.getValue() > FAIL_MAIL_GAP);
                }
                String d = String.valueOf(h / 24); // the UTC day
                if (!d.equals(day)) {
                    day = d;
                    PER_PERSON.clear();
                    newDay = true;
                }
            }
            if (dropped > 0) {
                Audit.local("mail_dropped", "warning", "count", String.valueOf(dropped));
            }
            if (targeted > FAIL_SUMMARIES_PER_HOUR) {
                // Many people at once: the administrators hear about it instead of thousands of personal mails.
                Audit.local("notify_many_targets", "warning", "people", String.valueOf(targeted));
            }
            for (Mail m : fails) {
                if (!enqueue(m)) {
                    synchronized (Notifier.class) {
                        FAIL_SENT.remove(m.accountId); // not queued: may be tried again next hour
                    }
                }
            }
            if ((newDay || expiryDue) && Settings.get().notifyUsers()) {
                expiryDue = true;
                expiring(); // throws: tried again next cycle (not only on the next day)
                expiryDue = false;
            }
            alerts();
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: notices failed: %s", JtZbrDirExtension.NAME, e.toString());
        } finally {
            // Queued mail goes out even when a step above failed this cycle.
            if ((!ALERTS.isEmpty() || !HIGH.isEmpty() || !LOW.isEmpty()) && SENDING.compareAndSet(false, true)) {
                try {
                    SENDER.execute(() -> {
                        try {
                            sendRun();
                        } finally {
                            SENDING.set(false); // whatever happened, even before sendRun's own try
                        }
                    });
                } catch (RuntimeException e) {
                    SENDING.set(false);
                }
            }
        }
    }

    /** Passwords that expire within EXPIRY_NOTICE_DAYS and were not announced yet (once each, soonest first). */
    private static void expiring() throws Exception {
        long limit = System.currentTimeMillis() / 1000 + EXPIRY_NOTICE_DAYS * 86400L;
        JSONObject done = State.getObject("expiry_noticed");
        JSONObject keep = new JSONObject();
        List<JSONObject> list = Creds.expiringBefore(limit);
        list.sort((a, b) -> Long.compare(a.optLong("expires"), b.optLong("expires")));
        for (JSONObject c : list) {
            String id = c.optString("id");
            if (done != null && done.has(id)) {
                keep.put(id, true);
                continue;
            }
            if (enqueue(new Mail(c.optString("account_id"), "expiring", null, Util.logSafe(c.optString("device"), 64),
                time(c.optLong("expires") * 1000)))) {
                keep.put(id, true);
            }
        }
        State.put("expiry_noticed", keep); // only ids still expiring: the map never outgrows the credentials
    }

    /**
     * Alert mails. Per alert code: a start mail when it begins (at most once an hour, also when it clears and comes
     * back), a "resolved" mail only after a start mail and only once it has been gone for RESOLVED_QUIET. The table
     * keeps a code for ALERT_GAP after it is over, so it is bounded by the alert codes.
     */
    private static void alerts() throws Exception {
        Settings st = Settings.get();
        if (st.alertRecipients().isEmpty()) {
            return;
        }
        JSONArray cur = Alerts.current(State.copy());
        JSONObject table;
        try {
            // The copy in memory is the latest this process wrote (also while state.json was unreadable).
            table = alertMailMem != null ? alertMailMem : State.getObject("alert_mail");
        } catch (RuntimeException e) {
            table = null; // state unreadable and nothing written yet: start empty, alert mails still go out
        }
        if (table == null) {
            table = new JSONObject();
        }
        JSONObject next = new JSONObject();
        long now = System.currentTimeMillis();
        Set<String> active = new LinkedHashSet<>();
        for (int i = 0; i < cur.length() && i < 100; i++) {
            JSONObject a = cur.getJSONObject(i);
            String code = a.optString("code");
            if (!code.matches("[a-z_]{1,48}") || !active.add(code)) {
                continue;
            }
            JSONObject was = table.optJSONObject(code);
            long sent = was == null ? 0 : was.optLong("sent", 0);
            // A start mail unless one already went out for this run of the alert; at most once an hour; a failed enqueue
            // is tried again on the next cycle (mailed stays false).
            // Mailed for this run of the alert, also when it came back during the quiet time before "resolved".
            boolean mailed = was != null && was.optBoolean("mailed") && (was.optBoolean("active") || now - was.optLong("gone", now) < RESOLVED_QUIET);
            if (!mailed && now - sent >= ALERT_GAP
                && enqueue(new Mail(null, "alert", null, a.optString("level"), code, Util.logSafe(a.optString("detail"), 200), now()))) {
                sent = now;
                mailed = true;
            }
            next.put(code, new JSONObject().put("active", true).put("sent", sent).put("mailed", mailed));
        }
        for (java.util.Iterator<?> it = table.keys(); it.hasNext();) {
            String code = String.valueOf(it.next());
            if (active.contains(code) || !code.matches("[a-z_]{1,48}")) {
                continue;
            }
            JSONObject was = table.getJSONObject(code);
            long gone = was.optBoolean("active") ? now : was.optLong("gone", now);
            boolean mailed = was.optBoolean("mailed");
            if (mailed && now - gone >= RESOLVED_QUIET) {
                if (enqueue(new Mail(null, "alert_resolved", null, "", code, "", now()))) {
                    mailed = false;
                }
            }
            if (mailed || now - was.optLong("sent", 0) < ALERT_GAP) {
                next.put(code, new JSONObject().put("active", false).put("sent", was.optLong("sent", 0)).put("gone", gone)
                    .put("mailed", mailed));
            }
        }
        alertMailMem = next;
        State.put("alert_mail", next);
    }

    // ---- the mail thread ----

    /** Sends queued mails, important ones first, within the hourly budgets and SEND_BUDGET_MS; stops at an SMTP error. */
    private static void sendRun() {
        long end = System.currentTimeMillis() + SEND_BUDGET_MS;
        @SuppressWarnings("unchecked")
        LinkedBlockingDeque<Mail>[] queues = new LinkedBlockingDeque[] { ALERTS, HIGH, LOW };
        boolean[] waitHour = new boolean[queues.length]; // this class's hourly budget is used: others still go out
        try {
            Provisioning prov = Provisioning.getInstance();
            while (System.currentTimeMillis() < end) {
                Mail m = null;
                int cls = -1;
                for (int k = 0; k < queues.length && m == null; k++) {
                    if (!waitHour[k]) {
                        m = takeDue(queues[k]); // a mail backing off never holds up the ones behind it
                        cls = k;
                        if (m == null) {
                            waitHour[k] = true;
                        }
                    }
                }
                if (m == null) {
                    return;
                }
                List<String> to = new ArrayList<>();
                List<String> lang = new ArrayList<>();
                try {
                    if (m.accountId == null) {
                        if (m.rcpts == null) {
                            m.rcpts = new ArrayList<>(Settings.get().alertRecipients());
                        }
                        for (String r : m.rcpts) {
                            to.add(r);
                            Account ra = null;
                            try {
                                ra = prov.getAccountByName(r);
                            } catch (Exception e) {
                                ra = null;
                            }
                            lang.add(ra == null ? "en" : lang(ra.getAttr("zimbraPrefLocale", "")));
                        }
                    } else {
                        Account a = prov.getAccountById(m.accountId);
                        if (a == null || !Provisioning.ACCOUNT_STATUS_ACTIVE.equals(a.getAccountStatus(prov))) {
                            continue;
                        }
                        if (m.mustBeName != null && !nameStillOwned(a, m.mustBeName)) {
                            continue; // the address now belongs to someone else (or not to this account): no mail
                        }
                        to.add(a.getName());
                        lang.add(lang(a.getAttr("zimbraPrefLocale", "")));
                    }
                } catch (Exception e) {
                    // The directory did not answer: the mail waits for the next run (never lost here).
                    requeue(m);
                    return;
                }
                if (!m.charged) {
                    int b = budget(m, to.size());
                    if (b < 0) {
                        dropped(); // this person has had enough mail today
                        continue;
                    }
                    if (b == 0) {
                        requeue(m);
                        waitHour[cls] = true;
                        continue;
                    }
                    m.charged = true;
                }
                for (int i = m.next; i < to.size(); i++) {
                    try {
                        deliverChecked(to.get(i), lang.get(i), m.key, m.args, m.accountId == null);
                        Stats.inc("mail_sent", 1);
                    } catch (VirtualMachineError e) {
                        throw e;
                    } catch (Throwable e) {
                        Stats.inc("mail_failed", 1);
                        if (permanent(e)) {
                            // This recipient will never take it (unknown, refused, bad address): skip them, go on.
                            ZimbraLog.extensions.warn("%s: notice refused for %s: %s", JtZbrDirExtension.NAME, Util.logSafe(to.get(i), 256),
                                Util.logSafe(e.toString(), 200));
                            dropped();
                            continue;
                        }
                        ZimbraLog.extensions.warn("%s: notice not sent (will retry): %s", JtZbrDirExtension.NAME, Util.logSafe(e.toString(), 200));
                        if (++m.tries >= MAX_TRIES || System.currentTimeMillis() - m.created > MAX_AGE_MS) {
                            dropped(); // a mail server that keeps failing: give up on this one
                            break;
                        }
                        m.next = i;
                        m.notBefore = System.currentTimeMillis() + Math.min(60L, 1L << Math.min(m.tries - 1, 6)) * 60_000L;
                        requeue(m); // the mail server is in trouble: stop this run, from this recipient next time
                        return;
                    }
                }
            }
        } catch (Exception e) {
            ZimbraLog.extensions.warn("%s: notices failed: %s", JtZbrDirExtension.NAME, Util.logSafe(e.toString(), 200));
        } finally {
            SENDING.set(false);
        }
    }

    static final int MAX_TRIES = 30; // with the back-off (up to an hour apart) about a day
    static final long MAX_AGE_MS = 24 * 3_600_000L;

    /** The first mail of the queue that is due (not backing off), taken out of it; null when none is. */
    private static Mail takeDue(LinkedBlockingDeque<Mail> q) {
        long now = System.currentTimeMillis();
        for (Mail m : q) { // weakly consistent: never throws while others add
            if (m.notBefore <= now && q.removeFirstOccurrence(m)) {
                return m;
            }
        }
        return null;
    }

    private static void requeue(Mail m) {
        if (!m.queue().offerFirst(m)) {
            dropped();
        }
    }

    /** A failure that retrying cannot fix: a 5xx reply, an invalid or unknown address, or a fault in this mail itself. */
    static boolean permanent(Throwable e) {
        for (Throwable t = e; t != null; t = t instanceof javax.mail.MessagingException && ((javax.mail.MessagingException) t).getNextException() != null
            ? ((javax.mail.MessagingException) t).getNextException() : t.getCause()) {
            if (t instanceof javax.mail.internet.AddressException) {
                return true;
            }
            // Only refusals of the recipient are about this mail; a 5xx at MAIL FROM or DATA is the server refusing
            // everything (temporary for us: the whole queue waits instead of being thrown away).
            if (t instanceof com.sun.mail.smtp.SMTPAddressFailedException && ((com.sun.mail.smtp.SMTPAddressFailedException) t).getReturnCode() >= 500) {
                return true;
            }
            if (t instanceof javax.mail.SendFailedException) {
                javax.mail.Address[] bad = ((javax.mail.SendFailedException) t).getInvalidAddresses();
                if (bad != null && bad.length > 0) {
                    return true;
                }
            }
            if (t == t.getCause()) {
                break;
            }
        }
        return e instanceof RuntimeException; // a fault in building this mail: retrying gives the same
    }

    /** 1: charged; 0: the hour's budget of its class is used (wait); -1: never (this person's day is full). */
    private static synchronized int budget(Mail m, int n) {
        if (m.accountId == null ? alertThisHour + n > ALERT_PER_HOUR
            : m.high() ? highThisHour + n > HIGH_PER_HOUR : lowThisHour + n > LOW_PER_HOUR) {
            return 0;
        }
        if (m.accountId != null) {
            if (PER_PERSON.size() >= MAX_OWNERS && !PER_PERSON.containsKey(m.accountId)) {
                return -1;
            }
            if (PER_PERSON.merge(m.accountId, 1, Integer::sum) > PER_PERSON_DAY) {
                return -1;
            }
        }
        if (m.accountId == null) {
            alertThisHour += n;
        } else if (m.high()) {
            highThisHour += n;
        } else {
            lowThisHour += n;
        }
        return 1;
    }

    /** Plain sockets for one SMTP session, kept so the watchdog can close them (at most a couple per session). */
    static final class KeptSockets extends javax.net.SocketFactory {
        private final java.util.List<java.net.Socket> made = java.util.Collections.synchronizedList(new ArrayList<>());

        private java.net.Socket keep(java.net.Socket s) {
            if (made.size() < 4) {
                made.add(s);
            }
            return s;
        }

        void closeAll() {
            synchronized (made) {
                for (java.net.Socket s : made) {
                    try {
                        s.close();
                    } catch (Exception e) {
                        // already closed
                    }
                }
            }
        }

        @Override
        public java.net.Socket createSocket() {
            return keep(new java.net.Socket());
        }

        @Override
        public java.net.Socket createSocket(String host, int port) throws java.io.IOException {
            return keep(new java.net.Socket(host, port));
        }

        @Override
        public java.net.Socket createSocket(String host, int port, java.net.InetAddress la, int lp) throws java.io.IOException {
            return keep(new java.net.Socket(host, port, la, lp));
        }

        @Override
        public java.net.Socket createSocket(java.net.InetAddress host, int port) throws java.io.IOException {
            return keep(new java.net.Socket(host, port));
        }

        @Override
        public java.net.Socket createSocket(java.net.InetAddress a, int port, java.net.InetAddress la, int lp) throws java.io.IOException {
            return keep(new java.net.Socket(a, port, la, lp));
        }
    }

    /** Stops the mail threads (extension unloaded). */
    static void shutdown() {
        SENDER.shutdownNow();
        CLOSER.shutdownNow();
    }

    /** Closes a transport that has not finished in time (a server can trickle its replies under the read timeout). */
    private static final java.util.concurrent.ScheduledThreadPoolExecutor CLOSER = new java.util.concurrent.ScheduledThreadPoolExecutor(1, r -> {
        Thread t = new Thread(r, "jt-zbr-dir-mail-watchdog");
        t.setDaemon(true);
        return t;
    });
    static {
        CLOSER.setRemoveOnCancelPolicy(true); // cancelled watchdogs leave the queue at once
    }
    static final long DELIVER_DEADLINE_MS = 90_000L;

    private static boolean nameStillOwned(Account a, String name) {
        if (a.getName().equalsIgnoreCase(name)) {
            return true;
        }
        for (String al : a.getMailAlias()) {
            if (al.equalsIgnoreCase(name)) {
                return true;
            }
        }
        return false;
    }

    static String lang(String locale) {
        String l = locale == null ? "" : locale.toLowerCase(Locale.ROOT);
        return l.startsWith("zh") ? "zh_TW" : l.startsWith("ja") ? "ja" : "en";
    }

    /** After a name-check failure, mail goes straight through Zimbra's own session this long (then checked again). */
    static final long TLS_NAME_FALLBACK_MS = 3_600_000L;
    /** At most one smtp_tls_name event (and so one alert start) in this time. */
    static final long TLS_NAME_EVENT_GAP_MS = 6 * 3_600_000L;
    private static volatile long tlsNameUntil;
    private static volatile long tlsNameEventAt;

    /**
     * Delivers with the server name check (CodeQL java/insecure-smtp-ssl). When the SMTP server's certificate does not
     * name the host Zimbra connects to (STARTTLS to localhost, an IP address or an internal name is common), the mail
     * is sent once more through Zimbra's own SMTP session unchanged, the way mailboxd sends its own mail, so notices
     * keep working; the administrator gets an alert (smtp_tls_name) and a warning event, at most every 6 hours.
     */
    private static void deliverChecked(String to, String lang, String key, String[] args, boolean alert) throws Exception {
        long now = System.currentTimeMillis();
        if (now < tlsNameUntil) {
            deliver(to, lang, key, args, alert, true);
            return;
        }
        try {
            deliver(to, lang, key, args, alert, false);
        } catch (Exception e) {
            if (!tlsNameFailure(e)) {
                throw e;
            }
            deliver(to, lang, key, args, alert, true); // a failure here is handled like any other (retry, back-off)
            tlsNameUntil = System.currentTimeMillis() + TLS_NAME_FALLBACK_MS;
            if (tlsNameEvent(System.currentTimeMillis())) {
                String host = "";
                try {
                    host = String.valueOf(com.zimbra.cs.util.JMSession.getSmtpSession().getProperty("mail.smtp.host"));
                } catch (Exception x) {
                    host = "";
                }
                ZimbraLog.extensions.warn("%s: the SMTP server's certificate does not name %s; notices are sent without the name check: %s",
                    JtZbrDirExtension.NAME, Util.logSafe(host, 256), Util.logSafe(e.toString(), 200));
                Audit.local("smtp_tls_name", "warning", "host", host, "error", Util.logSafe(e.toString(), 120));
            }
        }
    }

    /** True when an event is due (not more than one in TLS_NAME_EVENT_GAP_MS); records the time. */
    static synchronized boolean tlsNameEvent(long now) {
        if (tlsNameEventAt > 0 && now - tlsNameEventAt < TLS_NAME_EVENT_GAP_MS) {
            return false;
        }
        tlsNameEventAt = now;
        return true;
    }

    /**
     * A failure of the TLS layer towards the SMTP server: JavaMail's name check ("Can't verify identity of server"), a
     * failed STARTTLS ("Could not convert socket to TLS"), or an SSL handshake / certificate error anywhere in the
     * chain (causes and next exceptions, at most 16 levels). Address refusals and other SMTP replies are not.
     */
    static boolean tlsNameFailure(Throwable e) {
        Throwable t = e;
        for (int depth = 0; t != null && depth < 16; depth++) {
            if (t instanceof javax.net.ssl.SSLException || t instanceof java.security.cert.CertificateException) {
                return true;
            }
            String msg = t.getMessage();
            if (msg != null && (msg.startsWith("Can't verify identity of server") || msg.startsWith("Could not convert socket to TLS"))) {
                return true;
            }
            Throwable next = t instanceof javax.mail.MessagingException && ((javax.mail.MessagingException) t).getNextException() != null
                ? ((javax.mail.MessagingException) t).getNextException() : t.getCause();
            if (next == t) {
                break;
            }
            t = next;
        }
        return false;
    }

    private static void deliver(String to, String lang, String key, String[] args, boolean alert, boolean zimbraSession) throws Exception {
        Properties t = texts(lang);
        String subject = fill(t.getProperty("m_" + key + "_subject", key), args);
        String body = fill(t.getProperty("m_" + key + "_body", ""), args) + "\n\n" + t.getProperty("m_footer", "");
        // zimbraSession: Zimbra's own SMTP session object, unchanged (the fallback above); else ours with the name check
        javax.mail.Session ses = zimbraSession ? com.zimbra.cs.util.JMSession.getSmtpSession() : session();
        javax.mail.internet.MimeMessage msg = new javax.mail.internet.MimeMessage(ses);
        msg.setFrom(new javax.mail.internet.InternetAddress(from(to, alert)));
        msg.setRecipient(javax.mail.Message.RecipientType.TO, new javax.mail.internet.InternetAddress(to));
        msg.setSubject(subject, "UTF-8"); // encoded: no header injection
        msg.setText(body, "UTF-8");       // plain text only
        msg.setHeader("Auto-Submitted", "auto-generated");
        msg.setSentDate(new java.util.Date());
        msg.saveChanges();
        javax.mail.Transport tr = ses.getTransport(msg.getAllRecipients()[0]); // by address type, as Transport.send does
        Object kf = ses.getProperties().get("mail.smtp.socketFactory");
        java.util.concurrent.atomic.AtomicBoolean fired = new java.util.concurrent.atomic.AtomicBoolean();
        java.util.concurrent.ScheduledFuture<?> wd = CLOSER.schedule(() -> {
            fired.set(true);
            // The whole delivery has a deadline, not only each read. The transport's own close waits for the
            // send to finish (it is synchronized), so the socket underneath is closed instead.
            if (kf instanceof KeptSockets) {
                ((KeptSockets) kf).closeAll();
            }
            try {
                tr.close();
            } catch (Exception e) {
                // closing anyway
            }
        }, DELIVER_DEADLINE_MS, java.util.concurrent.TimeUnit.MILLISECONDS);
        try {
            tr.connect();
            tr.sendMessage(msg, msg.getAllRecipients());
        } catch (RuntimeException e) {
            if (fired.get()) {
                throw new javax.mail.MessagingException("delivery deadline reached"); // temporary, not this mail's fault
            }
            throw e;
        } finally {
            wd.cancel(false);
            try {
                tr.close();
            } catch (Exception e) {
                // already closed
            }
        }
    }

    /** Zimbra's SMTP session with short timeouts (a server that accepts and never answers cannot hold the thread). */
    private static javax.mail.Session session() throws Exception {
        javax.mail.Session s = com.zimbra.cs.util.JMSession.getSmtpSession();
        Properties p = s.getProperties();
        if ("true".equalsIgnoreCase(p.getProperty("mail.smtp.auth")) || "true".equalsIgnoreCase(p.getProperty("mail.smtps.auth"))) {
            return s; // keep Zimbra's authenticator as it is
        }
        Properties q = new Properties();
        q.putAll(p);
        for (String proto : new String[] { "smtp", "smtps" }) {
            q.setProperty("mail." + proto + ".connectiontimeout", "10000");
            q.setProperty("mail." + proto + ".timeout", "30000");
        }
        // When the connection uses SSL or STARTTLS, the server's certificate must name the host connected to.
        q.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        q.setProperty("mail.smtps.ssl.checkserveridentity", "true");
        q.put("mail.smtp.socketFactory", new KeptSockets()); // the watchdog closes the socket itself (see deliver)
        return javax.mail.Session.getInstance(q);
    }

    /** The sender: the configured address, else postmaster of the recipient's domain (alerts: of our own domain). */
    private static String from(String to, boolean alert) {
        Settings st = Settings.get();
        List<String> f = st.notifyFrom();
        if (!f.isEmpty()) {
            return f.get(0);
        }
        if (alert && !st.domains().isEmpty()) {
            return "postmaster@" + st.domains().get(0); // never a foreign domain's name (DMARC)
        }
        return "postmaster" + to.substring(to.indexOf('@'));
    }

    /** {0} {1} ... replaced by plain values; nothing is evaluated. */
    static String fill(String s, String[] args) {
        StringBuilder b = new StringBuilder(s.length() + 64);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '{' && i + 2 < s.length() && s.charAt(i + 2) == '}' && Character.isDigit(s.charAt(i + 1))) {
                int k = s.charAt(i + 1) - '0';
                b.append(k < args.length ? args[k] : "");
                i += 2;
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    private static final Map<String, Properties> TEXTS = new HashMap<>();

    private static synchronized Properties texts(String lang) {
        return TEXTS.computeIfAbsent(lang, l -> {
            Properties p = new Properties();
            try (InputStream in = Notifier.class.getResourceAsStream("notify_" + l + ".properties");
                InputStreamReader r = in == null ? null : new InputStreamReader(in, StandardCharsets.UTF_8)) {
                if (r != null) {
                    p.load(r);
                }
            } catch (java.io.IOException | RuntimeException e) {
                // English keys as fallback
            }
            return p;
        });
    }

    private static String now() {
        return time(System.currentTimeMillis());
    }

    private static String time(long ms) {
        return DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm z").withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(ms));
    }
}
