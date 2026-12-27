package io.github.jasoncheng7115.zbrsso;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;

import org.w3c.dom.Attr;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NamedNodeMap;
import org.w3c.dom.Node;
import org.xml.sax.ErrorHandler;
import org.xml.sax.SAXException;
import org.xml.sax.SAXParseException;

/** Reads XML from outside: the parser of the JDK itself, no DTD, nothing loaded from elsewhere, no duplicate ids. */
final class Xml {

    private static final int MAX_ELEMENTS = 20_000;
    private static final int MAX_DEPTH = 60;

    private Xml() {
    }

    static Document parse(byte[] xml) throws IOException {
        try {
            DocumentBuilderFactory f = DocumentBuilderFactory.newDefaultInstance();
            f.setNamespaceAware(true);
            f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true);
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
            f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
            f.setXIncludeAware(false);
            f.setExpandEntityReferences(true);   // only the five of XML itself can be there: with a DTD the document is refused
            DocumentBuilder b = f.newDocumentBuilder();
            b.setErrorHandler(new Strict());
            Document d = b.parse(new ByteArrayInputStream(xml));
            look(d.getDocumentElement());
            return d;
        } catch (ParserConfigurationException | SAXException e) {
            throw new IOException("bad XML: " + e.getMessage(), e);
        }
    }

    /** Without recursion: the depth comes from outside. */
    private static void look(Element root) throws IOException {
        Set<String> ids = new HashSet<>();
        int count = 0;
        int depth = 1;
        Node n = root;
        while (n != null) {
            if (n.getNodeType() == Node.ELEMENT_NODE) {
                if (++count > MAX_ELEMENTS || depth > MAX_DEPTH) {
                    throw new IOException("bad XML: too large");
                }
                NamedNodeMap all = n.getAttributes();
                for (int i = 0; i < all.getLength(); i++) {
                    Attr a = (Attr) all.item(i);
                    String name = a.getLocalName() == null ? a.getName() : a.getLocalName();
                    if ("id".equalsIgnoreCase(name) && !ids.add(a.getValue())) {
                        throw new IOException("bad XML: the same id twice");
                    }
                }
            }
            if (n.getFirstChild() != null) {
                n = n.getFirstChild();
                depth++;
                continue;
            }
            while (n != null && n != root && n.getNextSibling() == null) {
                n = n.getParentNode();
                depth--;
            }
            n = n == null || n == root ? null : n.getNextSibling();
        }
    }

    private static final class Strict implements ErrorHandler {
        @Override
        public void warning(SAXParseException e) throws SAXException {
            throw e;
        }

        @Override
        public void error(SAXParseException e) throws SAXException {
            throw e;
        }

        @Override
        public void fatalError(SAXParseException e) throws SAXException {
            throw e;
        }
    }

    static boolean is(Node n, String ns, String name) {
        return n != null && n.getNodeType() == Node.ELEMENT_NODE && ns.equals(n.getNamespaceURI()) && name.equals(n.getLocalName());
    }

    /** Direct children only: a search through the whole tree is how signed and unsigned parts get mixed up. */
    static List<Element> children(Element e, String ns, String name) {
        List<Element> out = new ArrayList<>();
        for (Node n = e == null ? null : e.getFirstChild(); n != null; n = n.getNextSibling()) {
            if (is(n, ns, name)) {
                out.add((Element) n);
            }
        }
        return out;
    }

    /** @return the only child of this name; null when there is none or more than one. */
    static Element child(Element e, String ns, String name) {
        List<Element> l = children(e, ns, name);
        return l.size() == 1 ? l.get(0) : null;
    }

    /** The whole text, also when there are comments in it. */
    static String text(Element e) {
        return e == null ? "" : e.getTextContent().trim();
    }

    static String escape(String s) {
        StringBuilder b = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                case '\'': b.append("&#39;"); break;
                default: b.append(c < ' ' ? ' ' : c);
            }
        }
        return b.toString();
    }
}
