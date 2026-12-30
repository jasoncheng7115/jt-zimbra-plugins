package io.github.jasoncheng7115.zbrdlp;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** The text of a PDF, read by pdftotext (package poppler-utils), and the pages that are only pictures. */
final class Pdf {

    /**
     * @param all   every page has text that was read; false: a scan, pictures of text, a password, too large or damaged
     * @param seen  what was recognised in pictures of pages
     * @param later how many pages wait for that; all is then true when nothing else is missing
     */
    record Text(String text, boolean all, List<String> seen, int later) { }

    static final int MAX_PAGES = 1000;
    private static final int FEW = 200, PICTURE = 500, MEMORY = 384;

    private Pdf() { }

    static boolean there() { return Run.there("pdftotext", "pdfimages"); }

    /**
     * @param budget at most so many bytes of text
     * @param look   null, or what reads the pages without text
     */
    static Text read(InputStream in, long millis, long budget, Ocr.Look look) throws IOException {
        long end = System.nanoTime() + millis * 1_000_000;
        Path f = Run.file(".pdf");
        try {
            String key = Ocr.save(in, f);
            if (key == null || System.nanoTime() > end) { return new Text("", false, List.of(), 0); }
            Run.Result r = Run.start(end, 10, MEMORY, budget, null, "pdftotext", "-q", "-enc", "UTF-8", "-l", String.valueOf(MAX_PAGES), f.toString(), "-");
            String text = new String(r.out(), StandardCharsets.UTF_8);
            Set<Integer> few = new TreeSet<>(), none = new TreeSet<>();
            int pages = 0, letters = 0;
            for (int i = 0; i < text.length(); i++) {
                char c = text.charAt(i);
                if (Character.isLetterOrDigit(c)) { letters++; }
                if (c == '\f') {
                    pages++;
                    if (letters == 0) { none.add(pages); } else if (letters < FEW) { few.add(pages); }
                    letters = 0;
                }
            }
            if (!r.good() || pages == 0 || pages >= MAX_PAGES) {
                boolean limit = look != null && (r.late() || pages >= MAX_PAGES);
                return new Text(text, false, List.of(), limit && look.miss().later() ? 1 : 0);
            }
            if (look == null && (!none.isEmpty() || few.isEmpty())) { return new Text(text, none.isEmpty(), List.of(), 0); }
            Run.Result p = Run.start(end, 10, MEMORY, 4 << 20, null, "pdfimages", "-list", "-l", String.valueOf(MAX_PAGES), f.toString());
            Set<Integer> pictures = pictures(new String(p.out(), StandardCharsets.UTF_8));
            if (p.good()) { few.retainAll(pictures); }   // a scan with nothing but the line of the scanner's program as text
            if (look == null) { return new Text(text, few.isEmpty(), List.of(), 0); }
            few.addAll(none);
            pictures.removeAll(few);
            List<String> seen = new ArrayList<>();
            int later = !p.good() && look.miss().later() ? 1 : 0;
            boolean all = p.good();
            for (Set<Integer> s : List.of(few, pictures)) {   // first the pages that have no other text
                for (int n : s) {
                    Ocr.Seen x = look.page(f, key, n);
                    if (x.later()) { later++; }
                    if (x.text() != null) { seen.add(x.text()); }
                    all &= x.whole();
                }
            }
            return new Text(text, all, seen, later);
        } finally {
            Files.deleteIfExists(f);
        }
    }

    /** the pages with pictures large enough to show a text; scanners write a page in stripes as well */
    static Set<Integer> pictures(String list) {
        Map<Integer, Long> high = new HashMap<>();
        for (String l : list.split("\n")) {
            String[] c = l.trim().split("\\s+");
            if (c.length > 4 && c[0].matches("\\d{1,6}") && c[3].matches("\\d{1,7}") && c[4].matches("\\d{1,7}") && Integer.parseInt(c[3]) >= PICTURE) { high.merge(Integer.parseInt(c[0]), Long.parseLong(c[4]), Long::sum); }
        }
        high.values().removeIf(h -> h < PICTURE);
        return new TreeSet<>(high.keySet());
    }
}
