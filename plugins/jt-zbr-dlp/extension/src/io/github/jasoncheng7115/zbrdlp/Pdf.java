package io.github.jasoncheng7115.zbrdlp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * The text of a PDF, read by pdftotext (package poppler-utils) in a process of its own: a file made to break its reader ends that process, not
 * mailboxd. The process has limits for time, memory and open files, cannot write files or start others and cannot gain rights (sudo).
 */
final class Pdf {

    /** @param all every page has text that was read; false: a scan, pictures of text, a password, too large or damaged */
    record Text(String text, boolean all) { }

    static final int MAX_PAGES = 1000;
    private static final long MAX_FILE = 64L << 20;
    private static final int FEW = 200, PICTURE = 500;
    private static final String BIN = "/usr/bin/";
    private static final List<String> NEEDED = List.of("pdftotext", "pdfimages", "timeout", "setpriv", "prlimit", "nice");

    private Pdf() { }

    static boolean there() { return NEEDED.stream().allMatch(n -> Files.isExecutable(Path.of(BIN + n))); }

    /** @param budget at most so many bytes of text */
    static Text read(InputStream in, long millis, long budget) throws IOException {
        long end = System.nanoTime() + millis * 1_000_000;
        Path f = Files.createTempFile("jt-zbr-dlp", ".pdf");   // only its owner can read it
        try {
            try (OutputStream out = Files.newOutputStream(f)) {
                byte[] b = new byte[65536];
                long n = 0;
                for (int k; (k = in.read(b)) > 0;) {
                    n += k;
                    if (n > MAX_FILE || System.nanoTime() > end) { return new Text("", false); }
                    out.write(b, 0, k);
                }
            }
            Result r = run(end, budget, "pdftotext", "-q", "-enc", "UTF-8", "-l", String.valueOf(MAX_PAGES), f.toString(), "-");
            Set<Integer> few = new HashSet<>();
            int pages = 0, letters = 0;
            boolean all = r.good;
            for (int i = 0; i < r.text.length(); i++) {
                char c = r.text.charAt(i);
                if (Character.isLetterOrDigit(c)) { letters++; }
                if (c == '\f') {
                    pages++;
                    all &= letters > 0;
                    if (letters < FEW) { few.add(pages); }
                    letters = 0;
                }
            }
            all &= pages > 0 && pages < MAX_PAGES;
            if (all && !few.isEmpty()) {   // a scan with nothing but the line of the scanner's program as text
                Result p = run(end, 4 << 20, "pdfimages", "-list", "-l", String.valueOf(MAX_PAGES), f.toString());
                all = p.good && !pictures(p.text, few);
            }
            return new Text(r.text, all);
        } finally {
            Files.deleteIfExists(f);
        }
    }

    /** whether one of these pages has a picture large enough to show a text */
    static boolean pictures(String list, Set<Integer> pages) {
        for (String l : list.split("\n")) {
            String[] c = l.trim().split("\\s+");
            if (c.length > 4 && c[0].matches("\\d{1,6}") && c[3].matches("\\d{1,7}") && c[4].matches("\\d{1,7}") && pages.contains(Integer.parseInt(c[0]))
                && Integer.parseInt(c[3]) >= PICTURE && Integer.parseInt(c[4]) >= PICTURE) { return true; }
        }
        return false;
    }

    private record Result(String text, boolean good) { }

    private static Result run(long end, long budget, String... command) throws IOException {
        long seconds = Math.min(10, (end - System.nanoTime()) / 1_000_000_000L);
        if (seconds < 1 || budget < 1) { return new Result("", false); }
        List<String> l = new ArrayList<>(List.of(BIN + "timeout", "-k", "1", String.valueOf(seconds), BIN + "setpriv", "--no-new-privs", BIN + "prlimit", "--as=402653184", "--cpu=" + seconds,
            "--nproc=1", "--fsize=0", "--nofile=32", "--core=0", BIN + "nice", "-n", "10"));
        l.add(BIN + command[0]);
        l.addAll(List.of(command).subList(1, command.length));
        ProcessBuilder b = new ProcessBuilder(l).redirectError(ProcessBuilder.Redirect.DISCARD);
        b.environment().clear();
        b.environment().put("LC_ALL", "C.UTF-8");
        Process p = b.start();
        p.getOutputStream().close();
        try (InputStream in = p.getInputStream()) {   // ends at the latest when "timeout" does
            byte[] t = in.readNBytes((int) Math.min(budget + 1, Integer.MAX_VALUE - 8));
            boolean whole = t.length <= budget;
            if (!whole) { return new Result(new String(t, 0, (int) budget, StandardCharsets.UTF_8), false); }
            return new Result(new String(t, StandardCharsets.UTF_8), p.waitFor(seconds + 2, TimeUnit.SECONDS) && p.exitValue() == 0);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException(e);
        } finally {
            p.destroy();   // the end of "timeout" ends what it started
        }
    }
}
