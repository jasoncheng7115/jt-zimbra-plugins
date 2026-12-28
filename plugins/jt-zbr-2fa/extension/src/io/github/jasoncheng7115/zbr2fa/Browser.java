package io.github.jasoncheng7115.zbr2fa;

/** Name of browser and system for the list of trusted browsers: only words of this class, never text of the client. */
final class Browser {

    static final String UNKNOWN = "?-?";
    private static final String[][] BROWSERS = {{"Edg", "Edge"}, {"OPR/", "Opera"}, {"SamsungBrowser/", "Samsung Internet"},
        {"Firefox/", "Firefox"}, {"FxiOS/", "Firefox"}, {"CriOS/", "Chrome"}, {"Chrome/", "Chrome"}, {"Safari/", "Safari"}};
    private static final String[][] SYSTEMS = {{"Windows", "Windows"}, {"Android", "Android"}, {"iPhone", "iOS"}, {"iPad", "iPadOS"},
        {"CrOS", "ChromeOS"}, {"Mac OS X", "macOS"}, {"Linux", "Linux"}};

    private Browser() {
    }

    static String of(String userAgent) {
        String ua = userAgent == null ? "" : userAgent;
        return find(BROWSERS, ua) + "-" + find(SYSTEMS, ua);
    }

    private static String find(String[][] list, String ua) {
        for (String[] x : list) {
            if (ua.contains(x[0])) {
                return x[1];
            }
        }
        return "?";
    }
}
