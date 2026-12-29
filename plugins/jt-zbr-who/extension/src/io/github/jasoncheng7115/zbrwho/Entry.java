package io.github.jasoncheng7115.zbrwho;

/** One sign-in (or failed one) read from a log. path: what a program without a name asked for, to find its name; not kept. */
record Entry(long time, String account, Way way, String ip, String program, Result result, String path) {

    Entry(long time, String account, Way way, String ip, String program, Result result) { this(time, account, way, ip, program, result, ""); }

    enum Way { WEB, IMAP, POP3, SMTP, PHONE, DAV, ADMIN, OTHER }

    enum Result { OK, BAD_PASSWORD, REFUSED }
}
