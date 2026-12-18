package io.github.jasoncheng7115.zbrdir;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.locks.ReentrantLock;

import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Admin console "Browse directory" (SPEC 8.3): what the gateway is given with the SAVED settings, built the same way as
 * the push (Directory.build, then Sync's per-entry trimming), as an OU tree with counts, a paged person list, a search
 * and each entry's origin (GAL, AD export, or an AD entry that replaces the GAL one).
 *
 * Resource limits (mailboxd serves all mail): one build at a time (a second caller waits at most 30 s, then "busy");
 * one cached build (soft reference, 60 s, then dropped by Sync's schedule or replaced when the settings revision changes); at most MAX_NODES tree nodes
 * kept and MAX_TREE_NODES sent (breadth first, upper levels first); pages of at most PAGE entries and no page past
 * MAX_OFFSET; search terms of 2 to 64 characters; no recursion (the tree is walked with a queue, depth capped).
 */
final class Browse {

    static final int PAGE = 100;              // entries per page
    static final int MAX_OFFSET = 10_000;     // paging stops here: search or choose a smaller node
    static final int MAX_TREE_NODES = 3000;   // nodes sent to the page
    static final int MAX_NODES = 60_000;      // nodes counted (the gateway takes 50,000 OUs)
    static final int MAX_DEPTH = 1 + 16;      // domain + 16 OU levels (Sync / the gateway: 16)
    static final int MIN_Q = 2;
    static final int MAX_Q = 64;
    static final long TTL_MS = 60_000;
    static final long MIN_FRESH_MS = 10_000; // "fresh" rebuilds at most this often (heap of the mailbox process)

    private static final ReentrantLock LOCK = new ReentrantLock();
    private static Snap cache; // guarded by LOCK; a strong reference, dropped by expire() after TTL_MS

    private Browse() {
    }

    /** One tree node: a domain (depth 0) or an OU level under it. */
    static final class Node {
        final String name;
        final int parent;
        final int depth;
        int total;   // entries in this node and below
        int direct;  // entries in this node itself
        Map<String, Integer> kids; // folded name -> node index (null until the first child)

        Node(String name, int parent, int depth) {
            this.name = name;
            this.parent = parent;
            this.depth = depth;
        }
    }

    /** One build: never changed after it is made (shared by concurrent requests). */
    static final class Snap {
        long rev;
        long builtAt;
        List<JSONObject> entries;
        Map<String, String> origin;
        List<Node> nodes = new ArrayList<>();
        Map<String, Integer> roots = new HashMap<>(); // folded domain -> node index
        boolean nodesCapped;
        Map<String, Integer> excluded;
        List<String> rejected;
        List<String[]> lookalikes;
        String hash; // as Sync computes it for the snapshot push: equal to State "snap_hash" when the gateway has this
        int signin;  // sign-in only accounts (hidden in the GAL): a count only, never listed, searched or in the tree
    }

    /** OU names are compared like the gateway does for DNs (case folded); the first spelling seen is shown. */
    static String fold(String s) {
        return s.toLowerCase(Locale.ROOT);
    }

    static Snap build(Settings st, Keys keys) throws Exception {
        return of(Directory.build(st, keys, true), st.rev());
    }

    /** The browsable form of a built directory (separate from build() for the offline test). */
    static Snap of(Directory.Result d, long rev) {
        Snap s = new Snap();
        s.rev = rev;
        s.builtAt = System.currentTimeMillis();
        List<JSONObject> es = new ArrayList<>(d.entries);
        for (JSONObject e : es) {
            Sync.trimValues(e); // exactly what the push sends (entries of this build only: nothing shared is changed)
            Sync.trimPath(e);
        }
        s.hash = hashById(es, d.signin);
        s.signin = d.signin.size();
        Collections.sort(es, (a, b) -> {
            int c = a.optString("domain").compareTo(b.optString("domain"));
            if (c == 0) {
                c = sortName(a).compareTo(sortName(b));
            }
            return c != 0 ? c : a.optString("mail").compareTo(b.optString("mail"));
        });
        s.entries = Collections.unmodifiableList(es);
        s.origin = d.origin;
        s.excluded = d.excluded;
        s.rejected = d.rejected;
        s.lookalikes = d.lookalikes;
        for (JSONObject e : es) {
            String dom = e.optString("domain");
            Integer root = s.roots.get(fold(dom));
            if (root == null) {
                if (s.nodes.size() >= MAX_NODES) {
                    s.nodesCapped = true;
                    continue;
                }
                root = s.nodes.size();
                s.nodes.add(new Node(dom, -1, 0));
                s.roots.put(fold(dom), root);
            }
            int curIdx = root;
            Node cur = s.nodes.get(root);
            cur.total++;
            JSONArray path = e.optJSONArray("path");
            int n = path == null ? 0 : Math.min(path.length(), MAX_DEPTH - 1);
            boolean placed = true;
            for (int i = 0; i < n; i++) { // a plain loop over at most 16 levels
                String name = path.optString(i);
                if (cur.kids == null) {
                    cur.kids = new HashMap<>();
                }
                Integer k = cur.kids.get(fold(name));
                if (k == null) {
                    if (s.nodes.size() >= MAX_NODES) {
                        s.nodesCapped = true;
                        placed = false; // counted in the levels above only
                        break;
                    }
                    k = s.nodes.size();
                    s.nodes.add(new Node(name, curIdx, cur.depth + 1));
                    cur.kids.put(fold(name), k);
                }
                curIdx = k;
                cur = s.nodes.get(k);
                cur.total++;
            }
            if (placed) {
                cur.direct++;
            }
        }
        return s;
    }

    /** SHA-256 over the entries in id order, as Sync does before a snapshot push. */
    static String hashById(List<JSONObject> es) {
        return hashById(es, Collections.<JSONObject>emptyList());
    }

    /** As Sync: the entries in id order, then (when there are any) a marker and the sign-in only accounts in id order. */
    static String hashById(List<JSONObject> es, List<JSONObject> signin) {
        List<JSONObject> byId = Sync.byId(es);
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            for (JSONObject e : byId) {
                md.update(e.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                md.update((byte) ',');
            }
            if (!signin.isEmpty()) {
                md.update("|signin|".getBytes(java.nio.charset.StandardCharsets.UTF_8));
            }
            for (JSONObject e : Sync.byId(signin)) {
                md.update(e.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                md.update((byte) ',');
            }
            return Util.hex(md.digest());
        } catch (java.security.NoSuchAlgorithmException ex) {
            return ""; // (SHA-256 is always there)
        }
    }

    private static String sortName(JSONObject e) {
        JSONObject a = e.optJSONObject("attrs");
        JSONArray dn = a == null ? null : a.optJSONArray("displayName");
        return (dn == null || dn.length() == 0 ? e.optString("mail") : dn.optString(0)).toLowerCase(Locale.ROOT);
    }

    /** The cached build for the saved settings, or a new one; null when another build is running (no waiting: an admin
     * request never parks a mailboxd thread). A forced rebuild is honoured at most every MIN_FRESH_MS. */
    static Snap snap(boolean fresh) throws Exception {
        Settings st = Settings.get();
        if (!LOCK.tryLock()) {
            return null;
        }
        try {
            Snap s = cache;
            long now = System.currentTimeMillis();
            boolean force = fresh && s != null && (now - s.builtAt >= MIN_FRESH_MS || now < s.builtAt);
            if (force || s == null || s.rev != st.rev() || now - s.builtAt > TTL_MS || now < s.builtAt) {
                cache = null;
                s = null; // the old build can go before the new one is made
                s = build(st, Keys.get());
                cache = s;
            }
            return s;
        } finally {
            LOCK.unlock();
        }
    }

    /** Drops the cached build once it is older than TTL_MS (called by Sync's schedule; never waits for the lock). */
    static void expire() {
        if (LOCK.tryLock()) {
            try {
                Snap s = cache;
                long now = System.currentTimeMillis();
                if (s != null && (now - s.builtAt > TTL_MS || now < s.builtAt)) {
                    cache = null;
                }
            } finally {
                LOCK.unlock();
            }
        }
    }

    /** AdminHandler "browse": {"tree": bool, "fresh": bool, "node": [domain, ou...], "q": "...", "page": n}. */
    static void handle(String admin, String ip, JSONObject body, HttpServletResponse resp) throws Exception {
        boolean tree = body.optBoolean("tree", false);
        String rawQ = body.optString("q", "");
        String q = rawQ.length() > 4 * MAX_Q ? "" : Util.clean(rawQ, MAX_Q + 1).trim();
        int qLen = q.codePointCount(0, q.length());
        if (qLen > MAX_Q || rawQ.length() > 4 * MAX_Q) {
            Util.send(resp, 400, Util.err("q_long"));
            return;
        }
        if (qLen > 0 && qLen < MIN_Q) {
            Util.send(resp, 400, Util.err("q_short"));
            return;
        }
        List<String> node = new ArrayList<>();
        Object rawNode = body.opt("node");
        if (rawNode != null && rawNode != JSONObject.NULL) {
            JSONArray na = rawNode instanceof JSONArray ? (JSONArray) rawNode : null;
            if (na == null || na.length() > MAX_DEPTH) {
                Util.send(resp, 400, Util.err("node"));
                return;
            }
            for (int i = 0; i < na.length(); i++) {
                Object x = na.opt(i);
                if (!(x instanceof String) || ((String) x).length() > Directory.MAX_VALUE) {
                    Util.send(resp, 400, Util.err("node"));
                    return;
                }
                node.add(fold((String) x));
            }
        }
        int page = body.optInt("page", 0);
        if (page < 0 || (long) page * PAGE >= MAX_OFFSET) {
            Util.send(resp, 400, Util.err("page"));
            return;
        }
        // Every view is recorded: who looked and which kind of view (open, search, a tree node with its depth, a page),
        // not what was shown or searched for (the data and the search term stay out of the logs).
        Audit.local("admin_directory_browsed", "info", "admin", admin, "ip", ip, "part",
            tree ? "open" : !q.isEmpty() ? "search" : !node.isEmpty() ? "node" : "page", "depth", String.valueOf(node.size()),
            "page", String.valueOf(page));
        Snap s = snap(body.optBoolean("fresh", false));
        if (s == null) {
            Util.send(resp, 409, Util.err("browse_busy"));
            return;
        }
        JSONObject out = new JSONObject().put("built_at", s.builtAt).put("rev", s.rev).put("count", s.entries.size());
        out.put("list", list(s, node, q.toLowerCase(Locale.ROOT), page, Settings.get().baseDn()));
        if (tree) {
            putTree(s, out);
        }
        Util.send(resp, 200, out);
    }

    private static boolean inNode(JSONObject e, List<String> node) {
        if (node.isEmpty()) {
            return true;
        }
        if (!fold(e.optString("domain")).equals(node.get(0))) {
            return false;
        }
        JSONArray path = e.optJSONArray("path");
        int n = path == null ? 0 : path.length();
        if (n < node.size() - 1) {
            return false;
        }
        for (int i = 1; i < node.size(); i++) {
            if (!fold(path.optString(i - 1)).equals(node.get(i))) {
                return false;
            }
        }
        return true;
    }

    private static boolean contains(JSONArray v, String q) {
        for (int i = 0; v != null && i < v.length(); i++) {
            if (v.optString(i).toLowerCase(Locale.ROOT).contains(q)) {
                return true;
            }
        }
        return false;
    }

    /** Name (cn, displayName, sn, givenName) or address contains q (lower case). */
    static boolean matches(JSONObject e, String q) {
        if (q.isEmpty() || e.optString("mail").contains(q)) {
            return true;
        }
        JSONObject a = e.optJSONObject("attrs");
        return a != null && (contains(a.optJSONArray("cn"), q) || contains(a.optJSONArray("displayName"), q)
            || contains(a.optJSONArray("sn"), q) || contains(a.optJSONArray("givenName"), q));
    }

    static JSONObject list(Snap s, List<String> node, String q, int page, String base) throws Exception {
        int from = page * PAGE;
        int total = 0;
        JSONArray items = new JSONArray();
        for (JSONObject e : s.entries) {
            if (!inNode(e, node) || !matches(e, q)) {
                continue;
            }
            if (total >= from && total < from + PAGE) {
                items.put(item(s, e, base));
            }
            total++;
        }
        return new JSONObject().put("total", total).put("page", page).put("page_size", PAGE).put("max_offset", MAX_OFFSET)
            .put("items", items);
    }

    /** A copy of the published entry (the cached one is shared) with its origin and the DN the gateway gives it. */
    private static JSONObject item(Snap s, JSONObject e, String base) throws Exception {
        JSONObject c = new JSONObject();
        for (Iterator<?> it = e.keys(); it.hasNext();) {
            String k = String.valueOf(it.next());
            c.put(k, e.get(k));
        }
        String o = s.origin == null ? null : s.origin.get(e.optString("id"));
        String src = o == null ? "unknown" : o.indexOf(':') > 0 ? o.substring(0, o.indexOf(':')) : o;
        c.put("src", src);
        if (o != null && o.indexOf(':') > 0) {
            c.put("exporter", o.substring(o.indexOf(':') + 1));
        }
        c.put("dn", dn(e, base));
        return c;
    }

    /** uid=<id>,ou=<deepest>,...,ou=<top>,<base DN>, escaped like the gateway's dir.EscapeValue. */
    static String dn(JSONObject e, String base) {
        StringBuilder b = new StringBuilder("uid=").append(escape(e.optString("id")));
        JSONArray p = e.optJSONArray("path");
        for (int i = p == null ? -1 : p.length() - 1; i >= 0; i--) {
            b.append(",ou=").append(escape(p.optString(i)));
        }
        return b.append(',').append(base).toString();
    }

    static String escape(String v) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (",+\"\\<>;=".indexOf(c) >= 0 || (c == '#' && i == 0)) {
                b.append('\\').append(c);
            } else if (c == ' ' && (i == 0 || i == v.length() - 1)) {
                b.append("\\ ");
            } else if (c < 0x20 || c == 0x7f) {
                b.append('\\').append(Character.forDigit(c >> 4, 16)).append(Character.forDigit(c & 15, 16));
            } else {
                b.append(c);
            }
        }
        return b.toString();
    }

    /** The tree (breadth first, at most MAX_TREE_NODES), what was left out, the sources and the push state. */
    private static void putTree(Snap s, JSONObject out) throws Exception {
        Map<String, Integer> perExporter = new HashMap<>();
        treeJson(s, out, perExporter);
        Settings st = Settings.get();
        out.put("source", new JSONObject().put("sources", st.sources()).put("tree_source", st.treeSource())
            .put("domains", new JSONArray(st.domains())).put("publish_groups", st.publishGroups()));
        JSONArray exps = new JSONArray();
        JSONObject all = ImportHandler.exporters().optJSONObject("exporters");
        for (Iterator<?> it = all == null ? Collections.emptyIterator() : all.keys(); it.hasNext() && exps.length() < 1000;) {
            String k = String.valueOf(it.next());
            JSONObject e = all.optJSONObject(k);
            if (e == null || e.optBoolean("revoked")) {
                continue; // a revoked tool's data is gone (the AD export tools tab lists them)
            }
            JSONObject v = new JSONObject().put("id", k).put("published", perExporter.getOrDefault(k, 0));
            for (String f : new String[] { "name", "host", "last_import", "last_people" }) {
                if (e.has(f)) {
                    v.put(f, e.get(f));
                }
            }
            exps.put(v);
        }
        out.put("exporters", exps);

        JSONArray look = new JSONArray();
        for (String[] p : s.lookalikes) {
            look.put(new JSONArray().put(p[0]).put(p[1]));
        }
        out.put("excluded", new JSONObject(s.excluded)).put("rejected", new JSONArray(s.rejected)).put("lookalikes", look);

        JSONObject push = new JSONObject();
        JSONObject state = State.copy();
        for (String k : new String[] { "push_ok_at", "push_error", "snap_count", "hold" }) {
            if (state.has(k)) {
                push.put(k, state.get(k));
            }
        }
        push.put("same", !s.hash.isEmpty() && s.hash.equals(state.optString("snap_hash", "")));
        out.put("push", push);
    }

    /** Tree nodes and origin counts (no settings or files: also used by the offline test). */
    static void treeJson(Snap s, JSONObject out, Map<String, Integer> perExporter) throws Exception {
        JSONArray nodes = new JSONArray();
        Map<Integer, Integer> sent = new HashMap<>(); // node index -> position in "nodes" (bounded by MAX_TREE_NODES)
        ArrayDeque<Integer> queue = new ArrayDeque<>();
        List<Integer> rootIdx = new ArrayList<>(s.roots.values());
        rootIdx.sort((a, b) -> s.nodes.get(a).name.compareTo(s.nodes.get(b).name));
        queue.addAll(rootIdx);
        boolean cut = s.nodesCapped;
        while (!queue.isEmpty()) { // breadth first with a queue (no recursion); every node is queued once
            int i = queue.poll();
            Node n = s.nodes.get(i);
            if (nodes.length() >= MAX_TREE_NODES || n.depth >= MAX_DEPTH) {
                cut = true;
                break;
            }
            Integer parentPos = n.parent < 0 ? Integer.valueOf(-1) : sent.get(n.parent);
            if (parentPos == null) {
                cut = true;
                continue;
            }
            sent.put(i, nodes.length());
            nodes.put(new JSONObject().put("n", n.name).put("p", parentPos.intValue()).put("c", n.total).put("d", n.direct));
            if (n.kids != null) {
                List<Integer> k = new ArrayList<>(n.kids.values());
                k.sort((a, b) -> s.nodes.get(a).name.compareTo(s.nodes.get(b).name));
                queue.addAll(k);
            }
        }
        out.put("nodes", nodes).put("nodes_cut", cut);

        int gal = 0;
        int ad = 0;
        int merged = 0;
        int group = 0;
        for (JSONObject e : s.entries) {
            String o = s.origin == null ? null : s.origin.get(e.optString("id"));
            if (o == null) {
                continue;
            }
            if ("gal".equals(o)) {
                gal++;
            } else if ("group".equals(o)) {
                group++;
            } else {
                if (o.startsWith("merged:")) {
                    merged++;
                } else {
                    ad++;
                }
                String x = o.substring(o.indexOf(':') + 1);
                if (perExporter.size() < 1000 || perExporter.containsKey(x)) {
                    perExporter.merge(x, 1, Integer::sum);
                }
            }
        }
        out.put("counts", new JSONObject().put("gal", gal).put("ad", ad).put("merged", merged).put("group", group)
            .put("signin", s.signin));
    }
}
