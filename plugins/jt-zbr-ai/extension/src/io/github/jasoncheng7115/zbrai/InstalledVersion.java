package io.github.jasoncheng7115.zbrai;

import com.zimbra.common.util.ZimbraLog;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * The version of the installed jt-zbr-ai package, for everything that shows a version (Administration Console page,
 * info action, log, User-Agent). The installer writes it (Settings.BACKUP_DIR + {@link #FILE_NAME}) on every install and upgrade; a release that
 * does not change the Java code keeps the extension jar (no mailboxd restart), so the jar's own manifest version can be
 * older than the package. The file is re-read when it changes, so an upgrade without a restart shows at once.
 *
 * The file sits in a directory of the zimbra user: its content is checked (regular file, at most 32 bytes, exactly
 * x.y.z or x.y.z-dev) and never shown or logged as it is; anything else falls back to the jar's manifest version.
 */
final class InstalledVersion {

    /** In the plugin's configuration directory (Settings.BACKUP_DIR, /opt/zimbra/conf/jt-zbr-ai), written by the installer. */
    static final String FILE_NAME = "installed-version";
    static final int MAX_BYTES = 32;
    private static final Pattern VERSION = Pattern.compile("\\d{1,3}\\.\\d{1,3}\\.\\d{1,3}(-dev)?");

    /** Last state seen: file stamp (mtime, size; null: no regular file) and the version read for it (null: none / unusable). */
    private static final Object LOCK = new Object();
    private static boolean seen;
    private static List<Long> stamp;
    private static String value;
    private static String logged;

    private InstalledVersion() {
    }

    /** The installed package version, or {@code fallback} (the jar's manifest version) when the file is missing or bad. */
    static String get(String fallback) {
        return get(Settings.BACKUP_DIR.resolve(FILE_NAME), fallback);
    }

    static String get(Path p, String fallback) {
        List<Long> st = stampOf(p);
        String v;
        synchronized (LOCK) {
            if (!seen || !Objects.equals(st, stamp)) {
                seen = true;
                stamp = st;
                value = st == null ? null : read(p);
                if (value != null && logged != null && !value.equals(logged)) {
                    // the package was upgraded while mailboxd kept running (the version file changed)
                    ZimbraLog.extensions.info("%s %s: installed (was %s)",
                        JtZbrAiExtension.NAME, value, logged);
                }
                if (value != null) {
                    logged = value;
                }
            }
            v = value;
        }
        return v != null ? v : fallback;
    }

    /** [mtime in ns, size] of a regular file (no symbolic link), or null. */
    private static List<Long> stampOf(Path p) {
        try {
            BasicFileAttributes a = Files.readAttributes(p, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            return a.isRegularFile() ? Arrays.asList(a.lastModifiedTime().to(TimeUnit.NANOSECONDS), a.size()) : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** The version in the file, or null: a regular file of at most MAX_BYTES holding x.y.z (optional "-dev", newline). */
    static String read(Path p) {
        try {
            if (!Files.isRegularFile(p, LinkOption.NOFOLLOW_LINKS) || Files.size(p) > MAX_BYTES) {
                return null;
            }
            byte[] buf = new byte[MAX_BYTES + 1];
            int n = 0;
            try (InputStream in = Files.newInputStream(p, LinkOption.NOFOLLOW_LINKS)) {
                for (int r; n < buf.length && (r = in.read(buf, n, buf.length - n)) > 0; ) {
                    n += r;
                }
            }
            if (n > MAX_BYTES) {
                return null;
            }
            String s = new String(buf, 0, n, StandardCharsets.US_ASCII);
            if (s.endsWith("\n")) {
                s = s.substring(0, s.length() - 1);
            }
            return VERSION.matcher(s).matches() ? s : null;
        } catch (java.io.IOException | RuntimeException e) {
            return null;
        }
    }

    /** For tests: forget the cached state. */
    static void reset() {
        synchronized (LOCK) {
            seen = false;
            stamp = null;
            value = null;
            logged = null;
        }
    }
}
