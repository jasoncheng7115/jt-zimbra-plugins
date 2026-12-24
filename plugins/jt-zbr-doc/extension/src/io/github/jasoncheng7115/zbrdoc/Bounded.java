package io.github.jasoncheng7115.zbrdoc;

import java.io.StringReader;

import javax.xml.XMLConstants;
import javax.xml.parsers.SAXParserFactory;

import org.json.JSONException;
import org.json.JSONObject;
import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

/**
 * Size, depth and count limits that are checked before anything is parsed: org.json (and the canonical form of
 * {@link SettingsSig}) is recursive, and Zimbra lets a delegated administrator write any text into the stored settings,
 * so the text must be known to be small and flat before the signature can even be looked at. One pass, no recursion.
 */
final class Bounded {

    /**
     * Longest stored settings (characters, the XML around them included). The largest settings the settings page accepts
     * (10 servers with 50 addresses and 300 formats each) are about 60,000.
     */
    static final int MAX_SETTINGS = 512 * 1024;
    /** deepest nesting; the settings use 4 levels */
    static final int MAX_DEPTH = 20;
    /** most values and names in one text */
    static final int MAX_ITEMS = 50_000;
    /** longest number (or true, false, null) */
    static final int MAX_LITERAL = 40;
    private static final int MAX_XML_DEPTH = 16, MAX_XML_ELEMENTS = 1000;

    private Bounded() {
    }

    /**
     * May this text be given to org.json? Only the characters of standard JSON outside strings: org.json also takes
     * 'single quoted' strings, and a scan that does not know them would lose track of what is a string.
     */
    static boolean jsonOk(String s, int maxChars) {
        if (s.length() > maxChars) {
            return false;
        }
        int depth = 0, items = 0, literal = 0;
        boolean str = false, esc = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (str) {
                if (esc) {
                    esc = false;
                } else if (c == '\\') {
                    esc = true;
                } else if (c == '"') {
                    str = false;
                }
                continue;
            }
            if (c >= '0' && c <= '9' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c == '+' || c == '-' || c == '.') {
                if (++literal > MAX_LITERAL) {
                    return false;
                }
                continue;
            }
            literal = 0;
            switch (c) {
                case '"':
                    str = true;
                    break;
                case '{': case '[':
                    if (++depth > MAX_DEPTH || ++items > MAX_ITEMS) {
                        return false;
                    }
                    break;
                case '}': case ']':
                    depth--;
                    break;
                case ',': case ':':
                    if (++items > MAX_ITEMS) {
                        return false;
                    }
                    break;
                case ' ': case '\t': case '\r': case '\n':
                    break;
                default:
                    return false;
            }
        }
        return true;
    }

    /** Parses a JSON object of at most maxChars characters; JSONException when it is too large, too deep or malformed. */
    static JSONObject json(String s, int maxChars) throws JSONException {
        if (!jsonOk(s, maxChars)) {
            throw new JSONException("limits");
        }
        return new JSONObject(s);
    }

    /**
     * The text of the first property named "settings" in a zimlet configuration, or null. Read as a stream (no document
     * tree), no DTDs, at most {@link #MAX_XML_DEPTH} levels.
     */
    static String settingsProperty(String xml) throws Exception {
        if (xml.length() > MAX_SETTINGS) {
            throw new IllegalArgumentException("limits");
        }
        SAXParserFactory f = SAXParserFactory.newInstance();
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
        f.setFeature("http://xml.org/sax/features/external-general-entities", false);
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        f.setXIncludeAware(false);
        f.setNamespaceAware(false);
        StringBuilder text = new StringBuilder();
        int[] found = new int[1];   // 0 not yet, > 0 depth of the element being read, -1 done
        f.newSAXParser().parse(new InputSource(new StringReader(xml)), new DefaultHandler() {
            private int depth, elements;

            @Override
            public void startElement(String uri, String local, String name, Attributes a) throws SAXException {
                if (++depth > MAX_XML_DEPTH || ++elements > MAX_XML_ELEMENTS) {
                    throw new SAXException("limits");
                }
                if (found[0] == 0 && "property".equals(name) && "settings".equals(a.getValue("name"))) {
                    found[0] = depth;
                }
            }

            @Override
            public void endElement(String uri, String local, String name) {
                if (found[0] == depth) {
                    found[0] = -1;
                }
                depth--;
            }

            @Override
            public void characters(char[] ch, int start, int length) {
                if (found[0] > 0) {
                    text.append(ch, start, length);
                }
            }
        });
        return found[0] == 0 ? null : text.toString();
    }
}
