package io.github.jasoncheng7115.zbrdlp;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Starts a program of the operating system that reads a file from somebody else. A file made to break its reader ends that process, not mailboxd: it
 * has limits for time, memory and open files, cannot start others and cannot gain rights (sudo). Fixed programs, no shell.
 */
final class Run {

    /**
     * @param good the program ended by itself without an error and all of its output is here
     * @param late it had not enough time, memory or room, crashed, or could not be started
     * @param said the messages, when the output went to a file
     */
    record Result(byte[] out, boolean good, boolean late, String said) {
        Result(byte[] out, boolean good, boolean late) { this(out, good, late, ""); }
    }

    private static final String BIN = "/usr/bin/";
    private static final Set<Integer> LIMITS = Set.of(134, 137, 139, 152, 153);
    private static final Set<Process> RUNNING = ConcurrentHashMap.newKeySet();
    private static volatile Path folder;
    private static volatile boolean stopped;

    private Run() { }

    /** @param f the folder for files of mail while they are read; what a stopped server leaves there is deleted at the next start */
    static void open(Path f) {
        folder = f;
        stopped = false;
    }

    /** ends what is running: those who wait for it could not be interrupted */
    static void stop() {
        stopped = true;
        RUNNING.forEach(Process::destroy);
    }

    static boolean stopped() { return stopped; }

    /** only its owner can read it */
    static Path file(String end) throws IOException {
        Path f = folder;
        return f == null ? Files.createTempFile("jt-zbr-dlp", end) : Files.createTempFile(f, "jt-zbr-dlp", end);
    }

    static boolean there(String... programs) {
        for (String p : List.of("timeout", "setpriv", "prlimit", "nice")) { if (!Files.isExecutable(Path.of(BIN + p))) { return false; } }
        for (String p : programs) { if (!Files.isExecutable(Path.of(BIN + p))) { return false; } }
        return true;
    }

    /**
     * @param end  nanoTime after which nothing is started
     * @param most seconds, of the clock and of the processor
     * @param max  bytes of output
     * @param to   null, or the file for the output
     */
    static Result start(long end, int most, int megabytes, long max, Path to, String... command) throws IOException {
        long seconds = Math.min(most, (end - System.nanoTime()) / 1_000_000_000L);
        if (stopped) { throw new IOException("the server stops"); }
        if (seconds < 1 || max < 1) { return new Result(new byte[0], false, seconds < 1); }
        List<String> l = new ArrayList<>(List.of(BIN + "timeout", "-k", "1", String.valueOf(seconds), BIN + "setpriv", "--no-new-privs", BIN + "prlimit", "--as=" + ((long) megabytes << 20), "--cpu=" + seconds,
            "--nproc=1", "--fsize=" + (to == null ? 0 : max), "--nofile=32", "--core=0", BIN + "nice", "-n", "15"));
        l.add(BIN + command[0]);
        l.addAll(List.of(command).subList(1, command.length));
        ProcessBuilder b = new ProcessBuilder(l);
        if (to != null) { b.redirectOutput(to.toFile()); } else { b.redirectError(ProcessBuilder.Redirect.DISCARD); }
        b.environment().clear();
        b.environment().put("LC_ALL", "C.UTF-8");
        b.environment().put("OMP_THREAD_LIMIT", "1");
        Process p = b.start();
        RUNNING.add(p);
        try (InputStream in = to == null ? p.getInputStream() : p.getErrorStream()) {   // ends at the latest when "timeout" does
            p.getOutputStream().close();
            byte[] t = in.readNBytes(to == null ? (int) Math.min(max + 1, Integer.MAX_VALUE - 8) : 10_000);
            if (to != null) {
                in.transferTo(java.io.OutputStream.nullOutputStream());
            } else if (t.length > max) { return new Result(java.util.Arrays.copyOf(t, (int) max), false, false); }
            boolean ended = p.waitFor(seconds + 2, TimeUnit.SECONDS);
            if (stopped) { throw new IOException("the server stops"); }
            int e = ended ? p.exitValue() : 124;
            boolean late = e >= 124 && e <= 127 || LIMITS.contains(e);   // stopped by "timeout" or not started; signals: aborted, killed, crashed, the limits for the processor and for files
            return to == null ? new Result(t, e == 0, late) : new Result(new byte[0], e == 0, late, new String(t, java.nio.charset.StandardCharsets.ISO_8859_1));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } finally {
            RUNNING.remove(p);
            p.destroy();   // the end of "timeout" ends what it started
        }
    }
}
