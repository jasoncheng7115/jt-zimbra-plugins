package io.github.jasoncheng7115.zbrwho;

/**
 * One sign-in (or failed one) read from a log. path: what a program without a name asked for, to find its name; asked: the
 * folder a good sign-in asked for; both are not kept. by: not empty when this is no sign-in of the account but another
 * account (by) that read its shared folder.
 */
record Entry(long time, String account, Way way, String ip, String program, Result result, String path, String asked, String by, String folder) {

    Entry(long time, String account, Way way, String ip, String program, Result result) { this(time, account, way, ip, program, result, "", ""); }

    Entry(long time, String account, Way way, String ip, String program, Result result, String path, String asked) { this(time, account, way, ip, program, result, path, asked, "", ""); }

    enum Way { WEB, IMAP, POP3, SMTP, PHONE, DAV, ADMIN, OTHER }

    enum Result { OK, BAD_PASSWORD, REFUSED }
}
