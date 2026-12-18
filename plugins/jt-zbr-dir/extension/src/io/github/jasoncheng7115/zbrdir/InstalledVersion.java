package io.github.jasoncheng7115.zbrdir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

/** The installed plugin version (written by the installer), re-read when the file changes. */
final class InstalledVersion {

    static final Path PATH = Paths.get("/opt/zimbra/conf/jt-zbr-dir/VERSION");
    private static volatile String cached;
    private static volatile long mtime = -1;

    private InstalledVersion() {
    }

    static String get(String def) {
        try {
            long m = Files.getLastModifiedTime(PATH).toMillis();
            if (cached == null || m != mtime) {
                String v = new String(Files.readAllBytes(PATH), StandardCharsets.US_ASCII).trim();
                cached = v.matches("^[0-9]+\\.[0-9]+\\.[0-9]+$") ? v : def;
                mtime = m;
            }
            return cached;
        } catch (Exception e) {
            return def;
        }
    }
}
