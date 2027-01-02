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
 * has limits for time, memory and open files, cannot start others and cannot gain rights (sudo). Where the system allows it, the program runs in a box
 * of its own (namespaces of the kernel): it sees the programs of the system and the one file, but no mail, no keys, no other process and no network.
 * Fixed programs; the shell runs only the fixed text below, names and values reach it as arguments.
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
    /** with 1, and only with 1, a crash does not start the system's program for crash reports (as root, with the file of a stranger). mailboxd may have been
     *  started with 0 as its limit, and nothing can be above that; that program then sees a process in a box and leaves. */
    private static final int CORE = core();
    private static final Set<Integer> LIMITS = Set.of(134, 137, 139, 152, 153);
    /** the name of the file inside the box */
    private static final String INSIDE = "/in";
    /** $1 the file or nothing, then the command. Builds a small file system in memory, leaves the real one behind, gives up all rights. */
    private static final String BOX = """
        set -e
        umask 022
        f=$1; shift
        PATH=/usr/sbin:/usr/bin:/sbin:/bin
        mount -n -t tmpfs -o mode=755,size=1m,nosuid,nodev box /sys
        cd /sys
        mkdir old usr etc dev proc var var/cache
        for d in bin sbin lib lib32 lib64 libx32; do
          if [ -L /$d ]; then ln -s "$(readlink /$d)" $d; elif [ -d /$d ]; then mkdir $d; mount -n --rbind /$d $d; fi
        done
        mount -n --rbind /usr usr
        for p in etc/ld.so.cache etc/fonts etc/alternatives var/cache/fontconfig dev/null; do
          [ -e /$p ] || continue
          if [ -d /$p ]; then mkdir $p; else : > $p; fi
          mount -n --bind /$p $p
        done
        mount -n -t proc -o nosuid,nodev,noexec proc proc
        : > in
        [ -z "$f" ] || mount -n --bind "$f" in
        (echo 0 > /proc/sys/user/max_user_namespaces) 2>/dev/null || :
        pivot_root . old
        cd /
        umount -n -l /old
        rmdir old
        mount -n -o remount,bind,ro / || mount -n -o remount,ro /
        exec setpriv --no-new-privs --bounding-set=-all --inh-caps=-all /bin/sh -c '"$@"; exit $?' box "$@"
        """;
    private static final long AGAIN = 600_000_000_000L;
    private static final Object TRY = new Object();
    private static volatile boolean boxed;
    private static long tried;   // guarded by TRY; 0: never
    private static final Set<Process> RUNNING = ConcurrentHashMap.newKeySet();
    private static volatile Path folder;
    private static volatile boolean stopped;

    private Run() { }

    private static int core() {
        try {
            for (String l : Files.readAllLines(Path.of("/proc/self/limits"))) { if (l.matches("Max core file size +\\S+ +[1-9u].*")) { return 1; } }
        } catch (IOException e) {
            return 0;
        }
        return 0;
    }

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

    /** does the system allow the box? Tried until it works once (every ten minutes at most), then it has to work for every file */
    static boolean boxed() {
        if (boxed || stopped) { return boxed; }
        synchronized (TRY) {
            if (boxed || tried != 0 && System.nanoTime() - tried < AGAIN) { return boxed; }
            if (!there("unshare", "true") || !Files.isExecutable(Path.of("/bin/sh"))) { return false; }
            try {
                boxed = run(true, System.nanoTime() + 20_000_000_000L, 10, 200, 1000, null, "true").good();
            } catch (IOException e) {
                JtZbrDlpExtension.log("box", e);
            }
            tried = System.nanoTime() | 1;
            return boxed;
        }
    }

    /**
     * @param end  nanoTime after which nothing is started
     * @param most seconds, of the clock and of the processor
     * @param max  bytes of output
     * @param to   null, or the file for the output
     */
    static Result start(long end, int most, int megabytes, long max, Path to, String... command) throws IOException {
        return run(boxed(), end, most, megabytes, max, to, command);
    }

    private static Result run(boolean box, long end, int most, int megabytes, long max, Path to, String... command) throws IOException {
        long seconds = Math.min(most, (end - System.nanoTime()) / 1_000_000_000L);
        if (stopped) { throw new IOException("the server stops"); }
        if (seconds < 1 || max < 1) { return new Result(new byte[0], false, seconds < 1); }
        String file = "";
        command = command.clone();
        for (int i = 1; box && i < command.length; i++) {
            if (!command[i].startsWith("/")) { continue; }
            if (!file.isEmpty()) { throw new IOException("one file at a time"); }
            file = command[i];
            command[i] = INSIDE;
        }
        List<String> l = new ArrayList<>(box
            ? List.of(BIN + "timeout", "-k", "1", "-s", "KILL", String.valueOf(seconds), BIN + "unshare", "-Urmnpiu", "--fork", "--kill-child", "/bin/sh", "-c", BOX, "box", file)
            : List.of(BIN + "timeout", "-k", "1", String.valueOf(seconds), BIN + "setpriv", "--no-new-privs"));
        l.addAll(List.of(BIN + "prlimit", "--as=" + ((long) megabytes << 20), "--cpu=" + seconds,
            "--nproc=1", "--fsize=" + (to == null ? 0 : max), "--nofile=32", "--core=" + CORE, BIN + "nice", "-n", "15"));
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
