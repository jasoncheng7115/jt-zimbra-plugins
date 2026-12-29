package io.github.jasoncheng7115.zbrdlp;

import com.zimbra.common.service.ServiceException;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;
import com.zimbra.cs.rmgmt.RemoteManager;
import com.zimbra.cs.rmgmt.RemoteResult;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/** Postfix's hold queue, with Zimbra's own commands: here directly, on another mail server the way Zimbra's console does it. */
class Queue {

    static final String ID = "[A-F0-9]{6,20}|[0-9BCDFGHJKLMNPQRSTVWXYZbcdfghjklmnpqrstvwxyz]{10,40}";
    private static final String LIB = "/opt/zimbra/libexec/", SBIN = "/opt/zimbra/common/sbin/";
    private static final int MAX = 64 << 20;

    record Entry(long time, String from) { }

    /** what is on hold there; host: name of the mail server, empty for this one */
    Map<String, Entry> held(String host) throws IOException {
        return parse(local(host) ? run("sudo", LIB + "zmqstat", "hold") : remote(host, "zmqstat hold"));
    }

    static Map<String, Entry> parse(String s) {
        Map<String, Entry> m = new HashMap<>();
        String id = "", from = "";
        long time = 0;
        for (String l : (s + "\n\n").split("\n", -1)) {
            if (l.startsWith("id=")) { id = l.substring(3).trim(); }
            if (l.startsWith("time=") && l.substring(5).trim().matches("\\d{1,12}")) { time = Long.parseLong(l.substring(5).trim()) * 1000; }
            if (l.startsWith("from=")) { from = l.substring(5).trim().toLowerCase(Locale.ROOT); }
            if (l.isEmpty() && !id.isEmpty()) {
                m.put(id, new Entry(time, from));
                id = "";
                from = "";
                time = 0;
            }
        }
        return m;
    }

    String milters() throws IOException { return run(SBIN + "postconf", "-h", "smtpd_milters").trim(); }

    void release(String host, String id) throws IOException {
        act(host, "release", id);
        if (local(host)) { run(SBIN + "postqueue", "-i", id); } else { remote(host, "flushqueue"); }   // else it waits for the next round
    }

    void delete(String host, String id) throws IOException { act(host, "delete", id); }

    private void act(String host, String what, String id) throws IOException {
        if (!id.matches(ID)) { throw new IOException("queue number"); }
        if (local(host)) { run(LIB + "zmqaction", what, "hold", id); } else { remote(host, "zmqaction " + what + " hold " + id); }
    }

    private static boolean local(String host) throws IOException {
        try {
            return host.isEmpty() || host.equalsIgnoreCase(Provisioning.getInstance().getLocalServer().getName());
        } catch (ServiceException e) {
            throw new IOException(e);
        }
    }

    private static String remote(String host, String command) throws IOException {
        try {
            Server s = Provisioning.getInstance().getServerByName(host);
            if (s == null) { throw new IOException("no server " + host); }
            RemoteResult r = RemoteManager.getRemoteManager(s).execute(command);
            byte[] b = r.getMStdout();
            return b == null ? "" : new String(b, StandardCharsets.UTF_8);
        } catch (ServiceException e) {
            throw new IOException("mail server " + host + " not reached", e);
        }
    }

    private static String run(String... command) throws IOException {
        Path out = Files.createTempFile("jt-zbr-dlp", ".out");
        try {
            Process p = new ProcessBuilder(command).redirectErrorStream(true).redirectInput(ProcessBuilder.Redirect.from(new java.io.File("/dev/null"))).redirectOutput(out.toFile()).start();
            if (!p.waitFor(60, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new IOException(command[command.length > 1 ? 1 : 0] + ": no answer");
            }
            if (p.exitValue() != 0) { throw new IOException(command[command.length > 1 ? 1 : 0] + ": code " + p.exitValue()); }
            try (InputStream in = Files.newInputStream(out)) { return new String(in.readNBytes(MAX), StandardCharsets.UTF_8); }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } finally {
            Files.deleteIfExists(out);
        }
    }
}
