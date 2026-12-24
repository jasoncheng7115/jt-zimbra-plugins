package io.github.jasoncheng7115.zbrai;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.mail.BodyPart;
import javax.mail.Multipart;
import javax.mail.Part;
import javax.mail.internet.InternetAddress;
import javax.mail.internet.MimeMessage;
import javax.mail.internet.MimeUtility;

import org.json.JSONArray;
import org.json.JSONObject;

import com.zimbra.cs.account.Account;
import com.zimbra.cs.mailbox.Mailbox;
import com.zimbra.cs.mailbox.MailboxManager;
import com.zimbra.cs.mailbox.Message;
import com.zimbra.cs.mailbox.OperationContext;

/**
 * Reads one message from the signed-in user's OWN mailbox and turns it into evidence for the AI:
 * selected headers, plain text, links (shown text + real target), attachment names.
 *
 * Only plain local item ids are accepted, and the mailbox is always the authenticated account's,
 * so shared folders, other accounts and admin "view mail" sessions are out of reach.
 * Nothing is written to disk.
 */
final class MailReader {

    static final Pattern ITEM_ID = Pattern.compile("^[1-9][0-9]{0,9}$");
    private static final int MAX_PART = 2 * 1024 * 1024;
    /** 1.2.4: for the AI features one part may be this long (pictures inside the HTML are left out before it is cut) */
    private static final int MAX_PART_READ = 6 * 1024 * 1024;
    private static final int MAX_HTML = 512 * 1024;
    // 1.2.4: limits for one whole message, checked while it is read (the limits above are per part)
    static final int MAX_PARTS = 1000;
    static final int MAX_NAMES = 500;
    static final int MAX_LINKS = 2000;
    private static final int MAX_HTML_READ = 2 * 1024 * 1024;   // without its pictures
    /** the patterns run over this much text; the model gets far less, and all links are read before */
    private static final int MAX_SCAN = 1024 * 1024;
    static final int MAX_TEXT_TOTAL = 6 * 1024 * 1024;
    private static final Pattern URL = Pattern.compile("(?i)\\bhttps?://[^\\s<>\"')\\]]+");
    /** Zero-width and text-direction characters: removed from what the model reads. */
    /** Marks where quoted history starts in HTML text (never taken from the mail: see {@link #html} and entities). */
    static final char QUOTE_MARK = '\uE000';
    /**
     * Where the quoted history of a reply starts in plain text: "On ... wrote:", "----- Original Message -----",
     * an Outlook header block (From:/Sent:), Chinese and Japanese equivalents, or two lines starting with "&gt;".
     */
    static final Pattern QUOTE_START = Pattern.compile("(?m)"
        + "^[ \\t]*On [^\\n]{1,200}(?:\\n[^\\n]{0,120})?wrote:[ \\t]*$"
        + "|^[ \\t]*-{2,}[ \\t]*(?:Original Message|原始郵件|原始邮件|元のメッセージ|Ursprüngliche Nachricht)[ \\t]*-{2,}"
        + "|^[ \\t]*(?:From|寄件者|發件人|发件人|差出人)[ \\t]*[:：][^\\n]*\\n(?:[^\\n]*\\n){0,2}[ \\t]*(?:Sent|Date|寄件日期|日期|發送時間|发送时间|送信日時)[ \\t]*[:：]"
        + "|^[ \\t]*(?:於|在)[^\\n]{1,160}(?:寫道|写道)[:：]?[ \\t]*$"
        + "|^[^\\n]{1,160}(?:さんは書きました|wrote)[:：][ \\t]*$"
        + "|^>[^\\n]*\\n>");
    /** A forwarded message is the content itself, not history. */
    static final Pattern FORWARD = Pattern.compile("(?i)Forwarded message|Begin forwarded message|轉寄的郵件|转发的邮件|転送されたメッセージ|轉寄郵件");
    static final Pattern FORWARD_SUBJECT = Pattern.compile("(?i)^\\s*(?:fwd?|轉寄|转发|転送)\\s*[:：]");
    static final int QUOTE_EXCERPT = 3000;

    /**
     * Zero-width, text-direction, filler, variation-selector and Unicode "tag" characters (used to smuggle text that
     * the reader does not see): removed from what the model reads.
     */
    static final Pattern INVISIBLE = Pattern.compile("[\\u200b-\\u200f\\u202a-\\u202e\\u2060-\\u206f\\ufeff\\u00ad\\u034f"
        + "\\u115f\\u1160\\u17b4\\u17b5\\u180b-\\u180e\\u2028\\u2029\\u3164\\ufe00-\\ufe0f\\uffa0\\ufff9-\\ufffb"
        + "\\x{E0000}-\\x{E007F}\\x{E0100}-\\x{E01EF}\\x{1D173}-\\x{1D17A}]");
    private static final Pattern PMG_FORMAT = Pattern.compile("(?i)results:\\s*-?\\d");
    private static final Pattern NUM_ENTITY = Pattern.compile("&#([xX][0-9a-fA-F]{1,6}|[0-9]{1,7});");

    private MailReader() {
    }

    static Message message(Account acct, String itemId) throws Exception {
        if (itemId == null || !ITEM_ID.matcher(itemId).matches()) {
            throw new Feature.UserError("message_id");
        }
        Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(acct);
        try {
            return mbox.getMessageById(new OperationContext(acct), Integer.parseInt(itemId));
        } catch (com.zimbra.common.service.ServiceException e) {
            throw new Feature.UserError("message_not_found");
        }
    }

    /** The conversation of msg, newest first, without drafts and without what is in Trash or Junk; null for a single message. */
    static java.util.List<Message> conversation(Account acct, Message msg, int max) throws Exception {
        return conversation(acct, msg, max, false);
    }

    /** upTo: only msg and the messages before it (same second: the order of arrival). */
    static java.util.List<Message> conversation(Account acct, Message msg, int max, boolean upTo) throws Exception {
        int cid = msg.getConversationId();
        if (cid <= 0) {
            return null;   // a message alone has a virtual (negative) conversation id
        }
        Mailbox mbox = MailboxManager.getInstance().getMailboxByAccount(acct);
        java.util.List<Message> all = mbox.getMessagesByConversation(new OperationContext(acct), cid,
            com.zimbra.cs.index.SortBy.DATE_DESC, upTo ? 2000 : max * 2 + 100);   // drafts, Trash and Junk are left out below
        java.util.List<Message> out = new java.util.ArrayList<>();
        for (Message m : all) {
            if (m.isDraft() || m.getFolderId() == Mailbox.ID_FOLDER_TRASH || m.getFolderId() == Mailbox.ID_FOLDER_SPAM) {
                continue;
            }
            if (upTo && (m.getDate() > msg.getDate() || m.getDate() == msg.getDate() && m.getId() > msg.getId())) {
                continue;
            }
            out.add(m);
            if (out.size() >= max) {
                break;
            }
        }
        return out;
    }

    private static final Pattern SIGNATURE = Pattern.compile("(?m)^-- ?$");

    /** The newly written text without the signature ("-- " line and below). */
    static String withoutSignature(String text) {
        Matcher m = SIGNATURE.matcher(text);
        int at = -1;
        while (m.find()) {
            at = m.start();   // the last delimiter: forwarded parts may contain earlier ones
        }
        return at > 0 && text.length() - at < 3000 ? text.substring(0, at).trim() : text;
    }

    /**
     * The messages of the conversation of msg (or msg alone), oldest first, numbered from 1, each with sender, date,
     * subject, attachment names and its newly written text (quoted history and signature removed). At most max messages:
     * the newest ones.
     */
    static java.util.List<JSONObject> thread(Account acct, Message msg, int max, int perMsg) throws Exception {
        return thread(conversation(acct, msg, max), msg, perMsg);
    }

    static java.util.List<JSONObject> thread(java.util.List<Message> conv, Message msg, int perMsg) throws Exception {
        if (conv == null || conv.isEmpty()) {
            conv = java.util.List.of(msg);
        }
        java.util.List<JSONObject> out = new java.util.ArrayList<>();
        int n = conv.size();
        for (int i = n - 1; i >= 0; i--) {   // conversation() is newest first
            Message m = conv.get(i);
            JSONObject e = evidence(m, perMsg);
            JSONArray att = new JSONArray();
            JSONArray a = e.optJSONArray("attachments");
            for (int k = 0; a != null && k < a.length(); k++) {
                att.put(a.getJSONObject(k).optString("name"));
            }
            out.add(new JSONObject().put("no", n - i).put("id", m.getId()).put("from", e.optString("from_address"))
                .put("name", e.optString("from_display_name")).put("date", e.optString("date")).put("subject", e.optString("subject"))
                .put("text", withoutSignature(e.optString("text"))).put("attachments", att)
                .put("sent_by_you", e.optBoolean("sent_by_you", false)));
        }
        return out;
    }

    /** The sender's address as {@link #evidence} gives it; "" when there is none. */
    static String fromAddress(Message msg) {
        try {
            javax.mail.Address[] from = msg.getMimeMessage().getFrom();
            return from != null && from.length > 0 && from[0] instanceof InternetAddress ? clip(((InternetAddress) from[0]).getAddress(), 254) : "";
        } catch (Exception e) {
            return "";
        }
    }

    /** Evidence for one message; text is cut to maxChars. */
    static JSONObject evidence(Message msg, int maxChars) throws Exception {
        JSONObject ev = evidence(msg.getMimeMessage(), msg.getSubject(), maxChars);
        if (msg.isFromMe()) {
            ev.put("sent_by_you", true);   // the user's own outgoing mail
        }
        return ev;
    }

    static JSONObject evidence(MimeMessage mm, String subject, int maxChars) throws Exception {
        JSONObject ev = new JSONObject();
        ev.put("from", header(mm, "From", 300));
        ev.put("reply_to", header(mm, "Reply-To", 300));
        ev.put("return_path", header(mm, "Return-Path", 300));
        ev.put("subject", clip(subject, 300));
        ev.put("date", header(mm, "Date", 80));
        ev.put("authentication_results", header(mm, "Authentication-Results", 1000));
        ev.put("received_spf", header(mm, "Received-SPF", 400));
        String pmg = header(mm, "X-PMG-Spam-Info", 1500);
        if (!PMG_FORMAT.matcher(pmg).find()) {
            String level = header(mm, "X-SPAM-LEVEL", 1500);   // PMG's default header (amavis' own is "***")
            pmg = PMG_FORMAT.matcher(level).find() ? level : "";
        }
        ev.put("pmg_spam_info", pmg);
        try {
            InternetAddress[] from = (InternetAddress[]) mm.getFrom();
            if (from != null && from.length > 0) {
                ev.put("from_address", clip(from[0].getAddress(), 254));
                ev.put("from_display_name", clip(utf8Fix(from[0].getPersonal()), 200));
            }
        } catch (Exception ignored) {
            // unparsable From: the raw header above is still there
        }

        Collect c = new Collect();
        c.maxPart = MAX_PART_READ;
        walk(mm, c, 0);
        // the model reads what the user sees: the HTML part when there is one (Zimbra shows it), else the plain text.
        // A plain-text alternative that says something else is reported, and checked for instructions to an AI.
        boolean hasHtml = c.htmlText.toString().replace(String.valueOf(QUOTE_MARK), "").trim().length() > 0;
        String text = hasHtml ? c.htmlText.toString() : c.plain.toString();
        if (hasHtml && c.plain.length() > 0 && altDiffers(c.plain.toString(), c.htmlText.toString())) {
            ev.put("alt_text_differs", true);
            if (c.hidden.length() < 20000) {
                c.hidden.append(clip(c.plain.toString(), 20000)).append(' ');
            }
        }
        LlmClient.stillWanted();
        int length = text.length();
        text = INVISIBLE.matcher(clip(text, MAX_SCAN)).replaceAll("");
        text = text.replaceAll("[ \\t\\x0B\\f\\r]+", " ").replaceAll("\\n\\s*\\n+", "\n\n").trim();
        // the quoted history of a reply is not what the user is asked about: the newly written part goes first,
        // the history only as a short excerpt (so content hidden in a "quote" is not invisible to the model)
        int cut = quoteStart(text, subject);
        String fresh = cut < 0 ? text : text.substring(0, cut).trim();
        String quoted = cut < 0 ? "" : text.substring(cut).replace(String.valueOf(QUOTE_MARK), "").trim();
        fresh = fresh.replace(String.valueOf(QUOTE_MARK), "");
        ev.put("text", clip(fresh, maxChars));
        ev.put("text_truncated", fresh.length() > maxChars || length > MAX_SCAN && cut < 0);
        ev.put("text_chars", length > MAX_SCAN && cut < 0 ? length : fresh.length());
        if (!quoted.isEmpty()) {
            int room = Math.max(0, Math.min(QUOTE_EXCERPT, maxChars - Math.min(fresh.length(), maxChars)));
            ev.put("quoted_history_chars", quoted.length());
            ev.put("quoted_history_excerpt", clip(quoted, Math.max(room, 800)));
        }
        // the model gets 40 links; the fixed rules check all of them (up to MAX_LINKS)
        JSONArray links = new JSONArray();
        JSONArray all = new JSONArray();
        String near = clip(fresh, 200_000), below = clip(quoted, 200_000);
        for (String l : c.links) {
            int i = l.indexOf('\u0000');
            String shown = l.substring(0, i), target = l.substring(i + 1);
            JSONObject o = new JSONObject().put("shown", clip(shown, 200)).put("target", clip(target, 500));
            // in the quoted history: after the HTML quote marker, or (plain text) found only below the cut
            if (cut >= 0 && (c.quotedLinks.contains(l)
                || (!near.contains(target) && below.contains(target))
                || (!shown.isEmpty() && shown.length() > 3 && !near.contains(shown) && below.contains(shown) && !near.contains(target)))) {
                o.put("quoted", true);
            }
            all.put(o);
            if (links.length() < 40) {
                links.put(o);
            }
        }
        ev.put("links", links);
        if (all.length() > links.length()) {
            ev.put("links_total", all.length());
        }
        ev.put(ALL_LINKS, all);
        ev.put("attachments", c.attachments);
        ev.put(ALL_NAMES, c.names);
        if (c.names.length() > c.attachments.length()) {
            ev.put("attachments_total", c.names.length());
        }
        if (c.odd) {
            ev.put("not_all_parts_read", true);
        }
        if (c.big) {
            ev.put("not_all_text_read", true);
        }
        String hidden = INVISIBLE.matcher(c.hidden.toString()).replaceAll("").replaceAll("\\s+", " ").trim();
        ev.put("hidden_text_chars", hidden.length());
        ev.put("hidden_instruction", Rules.AI_INSTRUCTION.matcher(hidden).find());
        return ev;
    }

    /**
     * 1.2.0 (signature-aware search): the text the user sees (the HTML part when there is one, else the plain text), the
     * quoted history included, at most maxChars characters; [text, Boolean has attachments].
     */
    static Object[] searchText(MimeMessage mm, int maxChars) throws Exception {
        Collect c = new Collect();
        walk(mm, c, 0);
        boolean hasHtml = c.htmlText.toString().replace(String.valueOf(QUOTE_MARK), "").trim().length() > 0;
        String text = hasHtml ? c.htmlText.toString() : c.plain.toString();
        text = INVISIBLE.matcher(text.replace(String.valueOf(QUOTE_MARK), "")).replaceAll("");
        return new Object[] { clip(text, maxChars), c.attachments.length() > 0 };
    }

    /** 1.2.3: at most this much text of a mail is read for its amounts */
    static final int MAX_AMOUNT_TEXT = 200_000;
    /** reply headers in German and French, for the amounts only (the other features keep {@link #QUOTE_START}) */
    private static final Pattern QUOTE_START_MORE = Pattern.compile("(?m)^[ \\t]*(?:Am|Le) [^\\n]{1,200}(?:schrieb|a écrit)[^\\n]{0,120}:[ \\t]*$"
        + "|^[ \\t]*(?:Von|De)[ \\t\\u00a0]?:[^\\n]*\\n(?:[^\\n]*\\n){0,2}[ \\t]*(?:Gesendet|Datum|Envoyé|Date)[ \\t\\u00a0]?:");
    private static final Pattern DOCUMENT = Pattern.compile("(?i)\\.(?:pdf|docx?|xlsx?|xlsm|pptx?|od[tsp]|rtf|zip|7z|rar|xml|p7m|html?|csv|tsv|txt|eml|msg|xps|pages|numbers)$|/(?:pdf|msword|rtf|zip|rfc822|html|csv|vnd\\.(?:openxmlformats|oasis|ms-excel))");
    private static final Pattern GAPS = Pattern.compile("[ \\t\\n\\r\\x01\\x02]+");

    /**
     * 1.2.3: the text of a mail for reading its amounts: {own text with the subject, quoted earlier mail, whether it carries a
     * document or was cut}. Table cells are separated by a tab and rows by a newline, inline tags do not split a number,
     * no-break and thin spaces are kept (they group digits), and the start of the quoted history is found.
     */
    static Object[] amountText(MimeMessage mm, String subject) throws Exception {
        Collect c = new Collect();
        c.cells = true;
        walk(mm, c, 0);
        boolean hasHtml = c.htmlText.toString().replace(String.valueOf(QUOTE_MARK), "").trim().length() > 0;
        String text = hasHtml ? c.htmlText.toString() : c.plain.toString().replace("\r", "");
        boolean document = c.cut || c.document || c.odd || c.big || text.length() > MAX_AMOUNT_TEXT;
        text = INVISIBLE.matcher(clip(text, MAX_AMOUNT_TEXT)).replaceAll("");
        for (int i = 0; i < c.attachments.length() && !document; i++) {
            JSONObject a = c.attachments.getJSONObject(i);
            document = DOCUMENT.matcher(a.optString("name")).find() || DOCUMENT.matcher(a.optString("type")).find();
        }
        int at = quoteStart(text, subject);
        if (subject == null || !FORWARD_SUBJECT.matcher(subject).find()) {
            Matcher m = QUOTE_START_MORE.matcher(text);
            if (m.find() && (at < 0 || m.start() < at) && !text.substring(0, m.start()).trim().isEmpty()) {
                at = m.start();
            }
        }
        String own = at < 0 ? text : text.substring(0, at), quoted = at < 0 ? "" : text.substring(at);
        String mark = String.valueOf(QUOTE_MARK);
        return new Object[] { (subject == null ? "" : clip(subject, 1000)) + "\n" + own.replace(mark, ""), quoted.replace(mark, ""), document };
    }

    /** the marks of {@link #html} for cells, rows and inline tags as white space */
    private static String gaps(String s) {
        String t = s.replaceAll("(?<=[0-9.,])\\x01+(?=[0-9.,])", "");
        return GAPS.matcher(t).replaceAll(m -> {
            String g = m.group();
            return g.indexOf('\n') >= 0 ? "\n" : g.indexOf('\t') >= 0 ? "\t" : g.indexOf('\u0002') >= 0 ? "\n" : " ";
        });
    }

    /**
     * True when the plain-text alternative is mostly text that the HTML part (what the user sees) does not contain:
     * compares 8-character pieces of both, letters and digits only, so formatting differences do not count.
     */
    static boolean altDiffers(String plain, String html) {
        String p = norm(plain), h = norm(html);
        if (p.length() < 200) {
            return false;
        }
        Set<String> seen = new java.util.HashSet<>();
        for (int i = 0; i + 8 <= h.length(); i += 1) {
            seen.add(h.substring(i, i + 8));
        }
        int total = 0, found = 0;
        for (int i = 0; i + 8 <= p.length(); i += 8) {
            total++;
            if (seen.contains(p.substring(i, i + 8))) {
                found++;
            }
        }
        return total > 0 && found * 10 < total * 5;   // less than half of the plain text appears in the HTML
    }

    private static String norm(String s) {
        StringBuilder b = new StringBuilder();
        String t = INVISIBLE.matcher(clip(s, 60000)).replaceAll("");
        t.codePoints().filter(Character::isLetterOrDigit).forEach(cp -> b.appendCodePoint(Character.toLowerCase(cp)));
        return b.toString();
    }

    /** Key of the full link list: for the rules and the grounding check, removed before the model sees the evidence. */
    static final String ALL_LINKS = "_all_links";
    /** 1.2.4: every attachment name, for the rules; removed like ALL_LINKS (the model gets the first 20). */
    static final String ALL_NAMES = "_all_attachments";

    /** Where the quoted history starts, or -1 (no quote, a forward, or nothing written above the quote). */
    static int quoteStart(String text, String subject) {
        if (subject != null && FORWARD_SUBJECT.matcher(subject).find()) {
            return -1;
        }
        int at = text.indexOf(QUOTE_MARK);
        Matcher m = QUOTE_START.matcher(text);
        if (m.find() && (at < 0 || m.start() < at)) {
            at = m.start();
        }
        if (at <= 0 || text.substring(0, at).trim().isEmpty()) {
            return -1;
        }
        String after = text.substring(at, Math.min(text.length(), at + 400));
        return FORWARD.matcher(after).find() ? -1 : at;
    }

    private static final class Collect {
        final StringBuilder plain = new StringBuilder();
        final StringBuilder htmlText = new StringBuilder();
        final Set<String> links = new LinkedHashSet<>();   // shown \0 target
        final Set<String> targets = new java.util.HashSet<>();
        final Set<String> quotedLinks = new java.util.HashSet<>();   // HTML links after the quote marker
        final JSONArray attachments = new JSONArray();
        final JSONArray names = new JSONArray();   // 1.2.4: all attachments, for the rules
        int maxPart = MAX_PART;
        int parts;       // 1.2.4: parts seen in the whole message
        long read;       // 1.2.4: characters of text decoded in the whole message
        boolean odd;     // 1.2.4: more parts, levels or attachments than are read
        boolean big;     // 1.2.4: more text or links than are read
        final StringBuilder hidden = new StringBuilder();   // invisible HTML text: never shown to the model
        final Set<String> hiddenClasses = new java.util.HashSet<>();   // CSS classes that hide text
        boolean cells;   // 1.2.3: table cells and rows are kept apart, currency entities decoded (amounts)
        boolean cut;     // 1.2.3: more text than read for the amounts
        boolean document;   // 1.2.3: a picture sent as an attachment (a scanned invoice; not a logo shown in the text)
    }

    private static void walk(Part p, Collect c, int depth) throws Exception {
        if (depth > 10 || ++c.parts > MAX_PARTS) {
            c.odd = true;
            return;
        }
        LlmClient.stillWanted();   // cancelled, or the job's time is over: do not read the rest
        String disp = p.getDisposition();
        String fileName = null;
        try {
            fileName = p.getFileName() == null ? null : MimeUtility.decodeText(p.getFileName());
        } catch (Exception ignored) {
            fileName = p.getFileName();
        }
        if (p.isMimeType("multipart/*")) {
            Multipart mp = (Multipart) p.getContent();
            for (int i = 0, n = mp.getCount(); i < n; i++) {
                if (c.parts >= MAX_PARTS) {
                    c.odd = true;
                    break;
                }
                BodyPart bp = mp.getBodyPart(i);
                walk(bp, c, depth + 1);
            }
            return;
        }
        boolean attachment = Part.ATTACHMENT.equalsIgnoreCase(disp) || fileName != null || p.isMimeType("message/rfc822");
        if (attachment) {
            c.document |= c.cells && Part.ATTACHMENT.equalsIgnoreCase(disp) && p.isMimeType("image/*");
            if (c.attachments.length() >= 20) {
                c.document = true;   // not all names are looked at
            }
            if (c.names.length() >= MAX_NAMES) {
                c.odd = true;
                return;
            }
            String type = p.getContentType() == null ? "" : p.getContentType().split(";")[0].trim();
            JSONObject a = new JSONObject().put("name", clipName(fileName == null ? "" : utf8Fix(fileName))).put("type", clip(type, 100));
            c.names.put(a);
            if (c.attachments.length() < 20) {
                c.attachments.put(a);
            }
            return;
        }
        if (c.cells && c.plain.length() + c.htmlText.length() > MAX_AMOUNT_TEXT) {
            c.cut = true;
            return;
        }
        if (c.cells && p.getSize() > (p.isMimeType("text/html") ? MAX_HTML : MAX_PART)) {
            c.cut = true;   // read in part or not at all
        }
        boolean plain = p.isMimeType("text/plain");
        if (!plain && !p.isMimeType("text/html")) {
            return;
        }
        if (c.read > MAX_TEXT_TOTAL) {
            c.big = true;
            return;
        }
        String t;
        if (plain || c.maxPart == MAX_PART) {
            c.big |= p.getSize() > c.maxPart;   // the start is read, and it is said that there is more
            t = text(p, c.maxPart);
        } else {
            boolean[] more = { false };
            t = htmlText(p, c.maxPart, more);
            c.big |= more[0];
        }
        c.read += t.length();
        if (plain) {
            c.plain.append(t).append('\n');
            Matcher m = URL.matcher(t);
            while (m.find()) {
                if (!c.targets.contains(m.group()) && c.targets.size() >= MAX_LINKS) {
                    c.big = true;
                    break;
                }
                c.targets.add(m.group());
                c.links.add(m.group() + '\u0000' + m.group());
            }
        } else {
            int max = c.maxPart == MAX_PART ? MAX_HTML : MAX_HTML_READ;
            c.big |= t.length() > max;
            html(clip(t, max), c);
        }
    }

    private static final Set<String> SKIP = Set.of("script", "style", "head", "title", "noscript", "template");
    private static final Set<String> VOID = Set.of("br", "img", "input", "meta", "link", "hr", "wbr", "col", "area", "base",
        "source", "track", "embed", "param");
    private static final Set<String> BLOCK = Set.of("br", "p", "div", "tr", "li", "h1", "h2", "h3", "h4", "h5", "h6",
        "table", "blockquote", "ul", "ol", "hr");
    private static final Pattern STYLE_ATTR = Pattern.compile("(?i)\\bstyle\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)')");
    private static final Pattern HIDDEN_STYLE = Pattern.compile("(?i)(?:^|[;\\s{])(?:display\\s*:\\s*none|visibility\\s*:\\s*hidden"
        + "|(?:font-size|opacity|max-height|height|width|max-width|line-height)\\s*:\\s*0(?:\\.0+)?(?:px|pt|em|rem|%)?\\s*(?:!important\\s*)?(?:;|$|})"
        // tiny text: font-size up to 2px / 2pt / 0.2em
        + "|font-size\\s*:\\s*(?:[0-2](?:\\.\\d+)?(?:px|pt)|0?\\.[0-2]\\d*(?:em|rem))"
        + "|opacity\\s*:\\s*0?\\.0\\d*"
        + "|color\\s*:\\s*transparent|color\\s*:\\s*rgba\\([^)]*,\\s*0(?:\\.0+)?\\s*\\)"
        // moved off the screen or clipped away
        + "|(?:left|top|right|text-indent|margin-left|margin-top)\\s*:\\s*-\\d{3,}"
        + "|clip\\s*:\\s*rect\\(\\s*0[^)]*\\)|clip-path\\s*:\\s*inset\\(\\s*50%"
        + "|transform\\s*:\\s*scale\\(\\s*0(?:\\.0+)?\\s*\\))");
    /** Same text and background colour in one style: white on white and the like. */
    private static final Pattern FG = Pattern.compile("(?i)(?:^|[;\\s{])color\\s*:\\s*([#a-z0-9]{3,20})");
    private static final Pattern BG = Pattern.compile("(?i)(?:^|[;\\s{])background(?:-color)?\\s*:\\s*([#a-z0-9]{3,20})");
    private static final Pattern CLASS_ATTR = Pattern.compile("(?i)\\bclass\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))");
    private static final Pattern CSS_RULE = Pattern.compile("([^{}]{1,300})\\{([^{}]{0,2000})\\}");
    private static final Pattern CSS_CLASS = Pattern.compile("\\.([A-Za-z_][A-Za-z0-9_-]{0,60})\\s*(?:,|$)");
    private static final Pattern HIDDEN_ATTR = Pattern.compile("(?i)(?:^|\\s)hidden(?:\\s|=|/|$)");
    private static final Pattern HREF = Pattern.compile("(?i)\\bhref\\s*=\\s*(?:\"([^\"]*)\"|'([^']*)'|([^\\s\"'>]+))");
    private static final Pattern QUOTE_TAG = Pattern.compile("(?i)^blockquote\\b|gmail_quote|divRplyFwdMsg|\\bid\\s*=\\s*[\"']?zwchr|yahoo_quoted|moz-cite-prefix");
    private static final Pattern TAG_NAME = Pattern.compile("^/?([a-zA-Z][a-zA-Z0-9]{0,15})");

    /**
     * One linear pass over the HTML (no backtracking regex over the whole body, so crafted mail cannot stall it):
     * visible text, links (shown text + target), invisible text (display:none, size 0, hidden ...) kept apart,
     * comments dropped (those talking to an AI are kept apart for the rules), script / style skipped.
     */
    static void html(String h, Collect c) {
        StringBuilder vis = new StringBuilder();
        StringBuilder hidden = new StringBuilder();
        String hiddenName = null;
        int hiddenDepth = 0;
        String href = null;
        StringBuilder linkText = null;
        boolean quoteMarked = false;
        boolean linkQuoted = false;
        h = h.replace(QUOTE_MARK, ' ');   // the marker is ours only
        int i = 0, n = h.length();
        while (i < n) {
            int lt = h.indexOf('<', i);
            String seg = h.substring(i, lt < 0 ? n : lt);
            if (c.cells) {   // white space of the source is no row or cell
                seg = seg.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').replace('\u0001', ' ').replace('\u0002', ' ');
            }
            if (!seg.isEmpty()) {
                if (hiddenDepth > 0) {
                    if (hidden.length() < 20000) {
                        hidden.append(seg);
                    }
                } else {
                    vis.append(seg);
                }
                if (linkText != null && linkText.length() < 4000) {
                    linkText.append(seg);
                }
            }
            if (lt < 0) {
                break;
            }
            if (h.startsWith("<!--", lt)) {
                int end = commentEnd(h, lt);
                String body = h.substring(Math.min(lt + 4, end), end);
                if (c.hidden.length() < 20000 && Rules.AI_INSTRUCTION.matcher(clip(body, 20000)).find()) {
                    c.hidden.append(clip(body, 20000)).append(' ');
                }
                i = end;
                continue;
            }
            int gt = h.indexOf('>', lt + 1);
            if (gt < 0) {
                break;   // unclosed tag: the rest is not text
            }
            String tag = h.substring(lt + 1, gt);
            i = gt + 1;
            Matcher nm = TAG_NAME.matcher(tag);
            if (!nm.find()) {
                continue;   // <!DOCTYPE>, <?xml?>, stray "<"
            }
            String name = nm.group(1).toLowerCase(java.util.Locale.ROOT);
            boolean closing = tag.startsWith("/");
            boolean selfClosing = tag.endsWith("/") || VOID.contains(name);
            String attrs = clip(tag.substring(nm.end()), 4000);
            if (!closing && SKIP.contains(name)) {   // skip to </name>
                int j = h.indexOf("</", i);
                while (j >= 0 && !h.regionMatches(true, j + 2, name, 0, name.length())) {
                    j = h.indexOf("</", j + 2);
                }
                if (name.equals("style")) {   // classes that hide text (.x {display:none}, white on white ...)
                    hiddenClasses(h.substring(i, j < 0 ? Math.min(n, i + 20000) : Math.min(j, i + 20000)), c.hiddenClasses);
                }
                int close = j < 0 ? -1 : h.indexOf('>', j);
                i = close < 0 ? n : close + 1;
                continue;
            }
            if (!closing && hiddenDepth == 0 && !quoteMarked && QUOTE_TAG.matcher(name + " " + attrs).find()) {
                vis.append('\n').append(QUOTE_MARK);
                quoteMarked = true;
            }
            if (c.cells) {   // a row, a cell, a line inside a cell (weaker than a cell), an inline tag
                (hiddenDepth > 0 ? hidden : vis).append(name.equals("tr") || name.equals("table") ? '\n' : name.equals("td") || name.equals("th") ? '\t'
                    : BLOCK.contains(name) ? '\u0002' : '\u0001');
            } else if (BLOCK.contains(name)) {
                (hiddenDepth > 0 ? hidden : vis).append('\n');
            } else {
                (hiddenDepth > 0 ? hidden : vis).append(' ');
            }
            if (hiddenDepth > 0) {
                if (name.equals(hiddenName) && !selfClosing) {
                    hiddenDepth += closing ? -1 : 1;
                }
            } else if (!closing && !selfClosing && isHidden(attrs, c.hiddenClasses)) {
                hiddenName = name;
                hiddenDepth = 1;
            }
            if (name.equals("a")) {
                if (linkText != null) {
                    addLink(c, linkText.toString(), href, linkQuoted);
                    linkText = null;
                }
                if (!closing) {
                    Matcher hm = HREF.matcher(attrs);
                    if (hm.find()) {
                        href = hm.group(1) != null ? hm.group(1) : hm.group(2) != null ? hm.group(2) : hm.group(3);
                        linkText = new StringBuilder();
                        linkQuoted = quoteMarked;
                    }
                }
            }
        }
        if (linkText != null) {
            addLink(c, linkText.toString(), href, linkQuoted);
        }
        c.htmlText.append(c.cells ? gaps(moneyEntities(vis.toString())) : entities(vis.toString())).append('\n');
        if (c.hidden.length() < 20000) {
            c.hidden.append(entities(hidden.toString())).append(' ');
        }
    }

    private static boolean isHidden(String attrs, Set<String> hiddenClasses) {
        if (HIDDEN_ATTR.matcher(attrs).find()) {
            return true;
        }
        Matcher m = STYLE_ATTR.matcher(attrs);
        while (m.find()) {
            String style = m.group(1) != null ? m.group(1) : m.group(2);
            if (hiddenStyle(style)) {
                return true;
            }
        }
        if (!hiddenClasses.isEmpty()) {
            Matcher cm = CLASS_ATTR.matcher(attrs);
            if (cm.find()) {
                String cls = cm.group(1) != null ? cm.group(1) : cm.group(2) != null ? cm.group(2) : cm.group(3);
                for (String one : cls.trim().split("\\s+")) {
                    if (hiddenClasses.contains(one)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    static boolean hiddenStyle(String style) {
        if (HIDDEN_STYLE.matcher(style).find()) {
            return true;
        }
        Matcher f = FG.matcher(style), b = BG.matcher(style);
        return f.find() && b.find() && colour(f.group(1)).equals(colour(b.group(1)));
    }

    /** #fff, #ffffff and white are the same colour; anything else compares as written. */
    private static String colour(String c) {
        String s = c.toLowerCase(java.util.Locale.ROOT);
        if (s.matches("#[0-9a-f]{3}")) {
            s = "#" + s.charAt(1) + s.charAt(1) + s.charAt(2) + s.charAt(2) + s.charAt(3) + s.charAt(3);
        }
        switch (s) {
            case "white": return "#ffffff";
            case "black": return "#000000";
            default: return s;
        }
    }

    private static void hiddenClasses(String css, Set<String> out) {
        Matcher r = CSS_RULE.matcher(css);
        while (r.find() && out.size() < 200) {
            if (!hiddenStyle(r.group(2))) {
                continue;
            }
            for (String sel : r.group(1).split(",")) {
                Matcher cm = CSS_CLASS.matcher(sel.trim());
                if (cm.find() && cm.start() == sel.trim().lastIndexOf('.')) {
                    out.add(cm.group(1));
                }
            }
        }
    }

    private static void addLink(Collect c, String shown, String href, boolean afterQuote) {
        if (href == null) {
            return;
        }
        String target = clip(entities(href).trim(), 1000);
        if (!c.targets.contains(target) && c.targets.size() >= MAX_LINKS || c.links.size() >= 3 * MAX_LINKS) {
            c.big = true;
            return;
        }
        c.targets.add(target);   // the text and the HTML version name the same links: each target counts once
        String s = INVISIBLE.matcher(entities(shown)).replaceAll("").replaceAll("\\s+", " ").trim();
        String key = clip(s, 300) + '\u0000' + target;
        c.links.add(key);
        if (afterQuote) {
            c.quotedLinks.add(key);
        }
    }

    /** The first HTML body part (not an attachment) of a message, at most 512 KB; null when there is none. */
    static String firstHtml(Part p, int depth) throws Exception {
        if (depth > 10) {
            return null;
        }
        if (p.isMimeType("multipart/*")) {
            Multipart mp = (Multipart) p.getContent();
            for (int i = 0; i < mp.getCount() && i < 100; i++) {
                String h = firstHtml(mp.getBodyPart(i), depth + 1);
                if (h != null) {
                    return h;
                }
            }
            return null;
        }
        if (Part.ATTACHMENT.equalsIgnoreCase(p.getDisposition()) || p.getFileName() != null || !p.isMimeType("text/html")) {
            return null;
        }
        boolean[] more = { false };
        String h = p.getSize() > MAX_HTML ? clip(htmlText(p, MAX_PART, more), MAX_HTML) : text(p, MAX_PART);
        return h.trim().isEmpty() ? null : h;
    }

    /** A long file name keeps its end: the extension decides what the file is. */
    static String clipName(String s) {
        return s.length() <= 200 ? s : s.substring(0, 120) + "\u2026" + s.substring(s.length() - 79);
    }

    /**
     * The HTML of a part without the pictures written into it (data:image/...;base64,...: megabytes without a word), at most
     * max bytes of what is left. They are dropped while reading, so a mail is not "too large" because of a photo.
     * more[0]: there was more than that.
     */
    static String htmlText(Part p, int max, boolean[] more) throws Exception {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(64 * 1024);
        byte[] mark = "data:image/".getBytes(StandardCharsets.US_ASCII);
        int hit = 0;
        boolean skipping = false;
        long in = 0;
        byte[] b = new byte[32 * 1024];
        try (InputStream is = p.getInputStream()) {
            read:
            for (int n; (n = is.read(b)) >= 0;) {
                LlmClient.stillWanted();
                in += n;
                for (int i = 0; i < n; i++) {
                    int c = b[i];
                    if (skipping) {
                        if (c != '"' && c != '\'' && c != '<' && c != '>' && c != ')' && (c > ' ' || c == '\r' || c == '\n' || c == '\t')) {
                            continue;
                        }
                        skipping = false;
                    }
                    if (out.size() >= max || in > MAX_RAW) {
                        more[0] = true;
                        break read;
                    }
                    out.write(c);
                    int low = c >= 'A' && c <= 'Z' ? c + 32 : c;
                    hit = low == mark[hit] ? hit + 1 : low == mark[0] ? 1 : 0;
                    if (hit == mark.length) {
                        skipping = true;
                        hit = 0;
                    }
                }
            }
        }
        return new String(out.toByteArray(), charset(p));
    }

    private static final long MAX_RAW = 64L * 1024 * 1024;

    private static java.nio.charset.Charset charset(Part p) {
        try {
            String name = new javax.mail.internet.ContentType(p.getContentType()).getParameter("charset");
            if (name != null) {
                return java.nio.charset.Charset.forName(MimeUtility.javaCharset(name));
            }
        } catch (Exception e) {
            // no usable charset: UTF-8
        }
        return StandardCharsets.UTF_8;
    }

    /**
     * Where a comment that starts at lt ("<!--") ends (the position after it), as browsers see it: "<!-->" and "<!--->"
     * are complete comments, and "--!>" ends one, too. An open comment runs to the end.
     */
    static int commentEnd(String h, int lt) {
        if (h.startsWith(">", lt + 4)) {
            return lt + 5;
        }
        if (h.startsWith("->", lt + 4)) {
            return lt + 6;
        }
        for (int i = h.indexOf("--", lt + 4); i >= 0; i = h.indexOf("--", i + 1)) {
            if (h.startsWith(">", i + 2)) {
                return i + 3;
            }
            if (h.startsWith("!>", i + 2)) {
                return i + 4;
            }
        }
        return h.length();
    }

    /** The text of a part, at most max bytes of it. */
    private static String text(Part p, int max) throws Exception {
        if (p.getSize() <= max) {
            try {
                Object o = p.getContent();
                if (o instanceof String) {
                    return (String) o;
                }
            } catch (java.io.UnsupportedEncodingException e) {
                // unknown charset: fall through to raw UTF-8
            }
        }
        try (InputStream in = p.getInputStream()) {
            return new String(in.readNBytes(max), p.getSize() <= max ? StandardCharsets.UTF_8 : charset(p));
        }
    }

    /** 1.2.3: {@link #entities} with the currency signs, and with the spaces that group digits kept as they are */
    private static String moneyEntities(String s) {
        return entities(s.replace("&nbsp;", "\u00a0").replace("&#160;", "\u00a0").replace("&thinsp;", "\u2009").replace("&euro;", "\u20ac").replace("&pound;", "\u00a3")
            .replace("&yen;", "\u00a5").replace("&rsquo;", "\u2019"));
    }

    private static String entities(String s) {
        s = NUM_ENTITY.matcher(s).replaceAll(mr -> {
            try {
                String n = mr.group(1);
                int cp = n.startsWith("x") || n.startsWith("X") ? Integer.parseInt(n.substring(1), 16) : Integer.parseInt(n);
                return Matcher.quoteReplacement(cp > 0 && cp < 0x110000 && cp != QUOTE_MARK ? new String(Character.toChars(cp)) : " ");
            } catch (NumberFormatException e) {
                return " ";
            }
        });
        return s.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
            .replace("&#39;", "'").replace("&amp;", "&");
    }

    private static String header(MimeMessage mm, String name, int max) {
        try {
            String[] v = mm.getHeader(name);
            if (v == null || v.length == 0) {
                return "";
            }
            String joined = String.join(" | ", v);
            try {
                joined = MimeUtility.decodeText(joined);
            } catch (Exception ignored) {
                // keep the raw value
            }
            return clip(utf8Fix(joined).replaceAll("\\s+", " "), max);
        } catch (Exception e) {
            return "";
        }
    }

    /** Raw 8-bit UTF-8 in a header (common in Asian mail) arrives as ISO-8859-1 characters: decode it again. */
    static String utf8Fix(String s) {
        if (s == null || s.chars().noneMatch(ch -> ch > 0x7f) || s.chars().anyMatch(ch -> ch > 0xff)) {
            return s;
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
                .decode(java.nio.ByteBuffer.wrap(s.getBytes(StandardCharsets.ISO_8859_1))).toString();
        } catch (java.nio.charset.CharacterCodingException e) {
            return s;   // really Latin-1
        }
    }

    static String clip(String s, int max) {
        return s == null ? "" : s.length() <= max ? s : s.substring(0, max);
    }
}
