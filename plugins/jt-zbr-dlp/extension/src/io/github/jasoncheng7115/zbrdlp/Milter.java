package io.github.jasoncheng7115.zbrdlp;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * Postfix asks here about every message (milter protocol, version 6). Mail that does not concern us is let go before its
 * body is sent. This class only speaks the protocol; what happens to a message is decided by {@link Judge}.
 */
final class Milter {

    static final int PORT = 7027;
    static final String USER_HEADER = "X-Authenticated-User";
    private static final int MAX_PACKET = 1 << 20, MAX_SESSIONS = 400, MAX_RCPTS = 10_000, IDLE_MS = 600_000;
    private static final int ADD_HEADERS = 0x10, QUARANTINE = 0x20, SKIP = 0x400;

    /** One message as Postfix described it. */
    static final class Envelope {
        String queueId = "", host = "", client = "", login = "", from = "";
        final List<String> to = new ArrayList<>();
        /** the account a mailbox server named; only read when the connection comes from one */
        String webUser = "";
        boolean fromMailbox;
        /** more recipients than are kept */
        boolean more;
        /** the mail server that asks */
        InetAddress peer;
        /** recipients outside, found by {@link Judge#concerns} */
        List<String> outside = List.of();
        long size;
    }

    enum Act { GO, HOLD, REFUSE, LATER }

    /** @param text for REFUSE: one line of printable ASCII */
    record Verdict(Act act, String text) {
        static final Verdict GO = new Verdict(Act.GO, ""), LATER = new Verdict(Act.LATER, "");
    }

    interface Judge {
        /** false: no message is looked at (switched off) */
        boolean on();
        boolean mailbox(String client);
        /** before the body is sent: does this message concern us? */
        boolean concerns(Envelope e);
        Verdict judge(Envelope e, Path message);
        /** take the header with the account's name off again */
        boolean strip();
        void failed(String what, Exception e);
    }

    private final Judge judge;
    private final Path temp;
    private final Set<Socket> open = ConcurrentHashMap.newKeySet();
    private final Semaphore slots = new Semaphore(MAX_SESSIONS);
    private volatile ServerSocket server;

    Milter(Judge judge, Path temp) {
        this.judge = judge;
        this.temp = temp;
    }

    /** @param peers null: only this host; otherwise who may connect from elsewhere */
    void start(int port, java.util.function.Predicate<InetAddress> peers) throws IOException {
        ServerSocket s = new ServerSocket();   // nosemgrep: unencrypted-socket (the milter protocol has no TLS; see start: this host or Zimbra servers only)
        s.setReuseAddress(true);
        s.bind(peers == null ? new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), port) : new InetSocketAddress(port), 200);
        server = s;
        Thread t = new Thread(() -> accept(s, peers), "jt-zbr-dlp-milter");
        t.setDaemon(true);
        t.start();
    }

    int port() { return server.getLocalPort(); }

    boolean running() { return server != null && !server.isClosed(); }

    /** no new questions; what is being answered goes on */
    void close() throws IOException { if (server != null) { server.close(); } }

    void stop() {
        try {
            close();
            for (Socket s : open) { s.close(); }
        } catch (IOException e) {
            judge.failed("stop", e);
        }
    }

    private void accept(ServerSocket s, java.util.function.Predicate<InetAddress> peers) {
        while (!s.isClosed()) {
            Socket c = null;
            try {
                c = s.accept();
                InetAddress a = c.getInetAddress();
                if (!a.isLoopbackAddress() && (peers == null || !peers.test(a)) || !slots.tryAcquire()) {
                    c.close();
                    continue;
                }
                Socket k = c;
                open.add(k);
                Thread t = new Thread(null, () -> {
                    try (k) {
                        k.setSoTimeout(IDLE_MS);
                        k.setTcpNoDelay(true);
                        new Session(k).run();
                    } catch (EOFException | java.net.SocketException | java.net.SocketTimeoutException e) {
                        return;   // the other side has gone
                    } catch (Exception e) {
                        judge.failed("session", e);
                    } finally {
                        open.remove(k);
                        slots.release();
                    }
                }, "jt-zbr-dlp-mail", 512 * 1024);
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (!s.isClosed()) {
                    judge.failed("accept", e);
                    pause();
                }
            } catch (Throwable e) {   // no thread left: this one must go on
                if (c != null) {
                    open.remove(c);
                    slots.release();
                    try { c.close(); } catch (IOException x) { judge.failed("close", x); }
                }
                judge.failed("accept", new IOException(e.toString()));
                pause();
            }
        }
    }

    private static void pause() {
        try { Thread.sleep(500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private final class Session {
        private final DataInputStream in;
        private final BufferedOutputStream out;
        private final InetAddress peer;
        private final Map<String, String> macros = new HashMap<>();
        private String client = "", host = "";
        private Envelope e = new Envelope();
        private boolean concerns, canSkip;
        private int userHeaders;
        private Path file;
        private OutputStream body;

        Session(Socket s) throws IOException {
            in = new DataInputStream(new BufferedInputStream(s.getInputStream(), 65536));
            out = new BufferedOutputStream(s.getOutputStream());
            peer = s.getInetAddress();
        }

        void run() throws IOException {
            try {
                while (true) {
                    int n = in.readInt();
                    if (n < 1 || n > MAX_PACKET) { throw new IOException("packet of " + n + " bytes"); }
                    byte[] d = in.readNBytes(n);
                    if (d.length < n) { throw new EOFException(); }
                    char c = (char) d[0];
                    if (c == 'Q') { return; }
                    step(c, d);
                    out.flush();
                }
            } finally {
                drop();
            }
        }

        private void step(char c, byte[] d) throws IOException {
            switch (c) {
                case 'O': {
                    if (d.length < 13) { throw new IOException("negotiation"); }
                    java.nio.ByteBuffer b = java.nio.ByteBuffer.wrap(d, 1, 12);
                    int version = b.getInt(), actions = b.getInt(), steps = b.getInt();
                    if (version < 6 || (actions & (ADD_HEADERS | QUARANTINE)) != (ADD_HEADERS | QUARANTINE)) { throw new IOException("Postfix without what is needed here"); }
                    canSkip = (steps & SKIP) != 0;
                    send('O', java.nio.ByteBuffer.allocate(12).putInt(6).putInt(ADD_HEADERS | QUARANTINE).putInt(steps & SKIP).array());
                    return;
                }
                case 'D': {
                    String[] v = strings(d, 2);
                    for (int i = 0; i + 1 < v.length && macros.size() < 100; i += 2) { macros.put(v[i].replaceAll("[{}]", ""), v[i + 1]); }
                    return;   // no answer to this one
                }
                case 'K':     // another client on the same connection
                    macros.clear();
                    reset();
                    client = "";
                    return;
                case 'A':
                    reset();
                    return;
                case 'C': {
                    macros.keySet().removeIf(k -> !k.equals("j") && !k.equals("v") && !k.startsWith("daemon"));
                    int z = 1;
                    while (z < d.length && d[z] != 0) { z++; }
                    String[] v = z + 4 < d.length && (d[z + 1] == '4' || d[z + 1] == '6') ? strings(d, z + 4) : new String[0];
                    client = v.length > 0 ? v[0].toLowerCase(Locale.ROOT).replaceFirst("^ipv6:", "") : "";
                    host = macros.getOrDefault("j", "");
                    send(judge.on() ? 'c' : 'a');
                    return;
                }
                case 'M': {
                    reset();
                    String[] v = strings(d, 1);
                    e.from = v.length > 0 ? address(v[0]) : "";
                    e.login = macros.getOrDefault("auth_authen", "");
                    e.client = client;
                    e.host = host;
                    e.peer = peer;
                    e.fromMailbox = e.login.isEmpty() && judge.mailbox(client);
                    macros.remove("auth_authen");
                    send(!judge.on() || e.from.isEmpty() && e.login.isEmpty() && !e.fromMailbox ? 'a' : 'c');   // no sender: reports about mail
                    return;
                }
                case 'R': {
                    String[] v = strings(d, 1);
                    if (v.length > 0) { if (e.to.size() < MAX_RCPTS) { e.to.add(address(v[0])); } else { e.more = true; } }
                    send('c');
                    return;
                }
                case 'T':
                    concerns = judge.concerns(e);
                    if (!concerns && !(e.fromMailbox && judge.strip())) {
                        send('a');
                        return;
                    }
                    if (concerns) {
                        file = Files.createTempFile(temp, "mail", ".eml");
                        body = new BufferedOutputStream(Files.newOutputStream(file), 65536);
                    }
                    send('c');
                    return;
                case 'L': {
                    int z = 1;
                    while (z < d.length && d[z] != 0) { z++; }
                    String name = new String(d, 1, z - 1, StandardCharsets.ISO_8859_1);
                    if (e.fromMailbox && name.equalsIgnoreCase(USER_HEADER)) {
                        userHeaders++;
                        e.webUser = strings(d, z + 1)[0].trim();   // the last one is Zimbra's; one before it came with the message
                    } else if (body != null) {
                        body.write(d, 1, z - 1);
                        body.write(':');
                        body.write(' ');
                        body.write(d, Math.min(z + 1, d.length), Math.max(0, d.length - z - 2));
                        body.write('\n');
                    }
                    send('c');
                    return;
                }
                case 'N':
                    if (body != null) { body.write('\n'); }
                    send('c');
                    return;
                case 'B':
                    if (body != null) {
                        body.write(d, 1, d.length - 1);
                        e.size += d.length - 1;
                    }
                    send(body == null && canSkip ? 's' : 'c');
                    return;
                case 'E':
                    if (body != null && d.length > 1) { body.write(d, 1, d.length - 1); }
                    end();
                    return;
                default:      // HELO, unknown commands
                    send('c');
            }
        }

        private void end() throws IOException {
            Verdict v = Verdict.GO;
            if (concerns) {
                body.close();
                body = null;
                e.queueId = macros.getOrDefault("i", "");
                e.size = Files.size(file);
                try {
                    v = judge.judge(e, file);
                } catch (RuntimeException x) {
                    judge.failed("message", x);
                    v = Verdict.LATER;
                }
            }
            if (v.act() == Act.GO || v.act() == Act.HOLD) {
                for (int i = judge.strip() ? userHeaders : 0; i > 0; i--) {
                    ByteArrayOutputStream b = new ByteArrayOutputStream();
                    b.write(new byte[] {0, 0, 0, (byte) i});
                    b.write((USER_HEADER + "\0\0").getBytes(StandardCharsets.US_ASCII));
                    send('m', b.toByteArray());
                }
            }
            switch (v.act()) {
                case HOLD:
                    send('q', "jt-zbr-dlp\0".getBytes(StandardCharsets.US_ASCII));
                    send('a');
                    break;
                case REFUSE:
                    send('y', ("550 5.7.1 " + v.text().replaceAll("[^ -$&-~]", " ") + "\0").getBytes(StandardCharsets.US_ASCII));
                    break;
                case LATER:
                    send('t');
                    break;
                default:
                    send('a');
            }
            reset();
        }

        private void reset() throws IOException {
            drop();
            e = new Envelope();
            concerns = false;
            userHeaders = 0;
        }

        private void drop() throws IOException {
            if (body != null) { body.close(); }
            body = null;
            if (file != null) { Files.deleteIfExists(file); }
            file = null;
        }

        private void send(char c, byte... d) throws IOException {
            int n = d.length + 1;
            out.write(new byte[] {(byte) (n >>> 24), (byte) (n >>> 16), (byte) (n >>> 8), (byte) n, (byte) c});
            out.write(d);
        }
    }

    private static String[] strings(byte[] d, int from) {
        String s = from >= d.length ? "" : new String(d, from, d.length - from, StandardCharsets.UTF_8);
        return s.split("\0", -1);
    }

    static String address(String a) {
        String s = a.trim();
        if (s.startsWith("<") && s.endsWith(">")) { s = s.substring(1, s.length() - 1); }
        return s.toLowerCase(Locale.ROOT);
    }
}
