const T = D.t;
const app = document.getElementById("app");

function t(key, ...a) {
    return (T[key] || key).replace(/\{(\d)\}/g, (m, i) => a[i] === undefined ? m : String(a[i]));
}

/* attributes: text, cls, on{Event}, everything else as it is; false and null are left out */
function el(tag, attrs, ...kids) {
    const e = document.createElement(tag);
    for (const [k, v] of Object.entries(attrs || {})) {
        if (v === false || v === null || v === undefined) { continue; }
        if (k === "text") { e.textContent = v; }
        else if (k === "cls") { e.className = v; }
        else if (k.startsWith("on")) { e.addEventListener(k.slice(2), v); }
        else { e.setAttribute(k, v === true ? "" : v); }
    }
    kids.flat().forEach(c => { if (c) { e.append(c); } });
    return e;
}

/* a text with one part in bold: the {0} */
function bold(key, value) {
    const [before, after] = (T[key] || key).split("{0}");
    return el("p", {}, before, el("b", { text: value }), after || "");
}

function button(key, run, cls) {
    return el("button", { type: "button", cls, text: t(key), onclick: run });
}

function field(key, attrs) {
    const input = el("input", Object.assign({ id: "f-" + key, name: key, type: "text", spellcheck: "false", autocapitalize: "none" }, attrs));
    return { input, box: el("div", {}, el("label", { cls: "f", for: "f-" + key, text: t(key) }), input) };
}

function check(key, text) {
    const input = el("input", { type: "checkbox", id: "f-" + key });
    return { input, box: el("div", { cls: "check" }, input, el("label", { for: "f-" + key, text })) };
}

/* our own address: answer or {error} */
async function ask(body) {
    try {
        const r = await fetch(D.post, { method: "POST", credentials: "same-origin", body: JSON.stringify(body),
            headers: { "Content-Type": "application/json", "X-JtZbr2fa": "1", "X-Zimbra-Csrf-Token": D.csrf || "" } });
        const o = await r.json();
        return r.ok ? o : { error: o.error || "internal" };
    } catch (e) {
        return { error: "network" };
    }
}

function errorText(code) {
    return t(T["error_" + code] ? "error_" + code : "error_internal");
}

/* a long domain name may only break after a dot */
function name(s) {
    return s.split(/(?<=\.)/).flatMap((x, i) => i ? [el("wbr"), x] : [x]);
}

/* steps at the left: names, the one that is on now; what to do at the right */
function show(title, steps, now, ...content) {
    const bad = el("p", { cls: "bad", role: "alert" });
    const h = el("h1", { text: title, tabindex: "-1" });
    const org = el("div", { cls: "org" }, D.logo ? el("img", { src: D.logo, alt: "" }) : null, name(D.org),
        el("small", { text: t(steps[0] === "step_app" ? "sub_setup" : D.csrf === undefined ? "sub_mail" : "settings") }));
    const list = el("ol", { cls: "steps" }, steps.map((s, i) => el("li", { cls: i < now ? "done" : i === now ? "now" : null,
        "data-n": i + 1, "aria-current": i === now ? "step" : null, text: t(s) })));
    document.title = title + (D.org ? " - " + D.org : "");
    app.replaceChildren(el("div", { cls: "page" }, el("div", { cls: "panel" }, el("aside", { cls: "rail" }, org, list),
        el("main", { cls: "main" }, h, content.slice(0, 1), bad, content.slice(1)))));
    (app.querySelector("input:not([type=checkbox])") || h).focus();
    return text => { bad.textContent = text || ""; };
}

/* a form with one button at a time in work */
function form(run, ...content) {
    const f = el("form", { novalidate: true, onsubmit: async e => {
        e.preventDefault();
        if (f.dataset.busy) { return; }
        f.dataset.busy = "1";
        const all = app.querySelectorAll("button:not(:disabled)");   // nobody goes elsewhere while the server works on it
        all.forEach(b => { b.disabled = true; });
        try { await run(); } finally { delete f.dataset.busy; all.forEach(b => { b.disabled = false; }); }
    } }, content);
    return f;
}

function submit(key) {
    return el("button", { type: "submit", text: t(key) });
}

function codeField() {
    return field("code", { cls: "code", inputmode: "numeric", autocomplete: "one-time-code", maxlength: "8" });
}

async function copy(text, b) {
    let ok = false;
    try {
        await navigator.clipboard.writeText(text);
        ok = true;
    } catch (e) {   // without https, or not allowed
        const a = el("textarea", { readonly: true });
        a.value = text;
        document.body.append(a);
        a.select();
        ok = document.execCommand("copy");
        a.remove();
    }
    if (ok) {
        const before = b.textContent;
        b.textContent = t("copied");
        setTimeout(() => { b.textContent = before; }, 2000);
    }
}

function picture(rows) {
    const ns = "http://www.w3.org/2000/svg", n = rows.length + 8;
    const svg = document.createElementNS(ns, "svg"), path = document.createElementNS(ns, "path");
    let d = "";
    rows.forEach((r, y) => { for (let x = 0; x < r.length; x++) { if (r[x] === "1") { d += "M" + (x + 4) + " " + (y + 4) + "h1v1h-1z"; } } });
    svg.setAttribute("viewBox", "0 0 " + n + " " + n);
    svg.setAttribute("shape-rendering", "crispEdges");
    svg.setAttribute("role", "img");
    svg.setAttribute("aria-label", t("qr_label"));
    path.setAttribute("d", d);
    svg.append(path);
    return svg;
}

const SETUP = ["step_app", "step_confirm", "step_keep"];

/* s: secret, qr; go: next step; cancel */
function showSecret(s, steps, go, cancel) {
    const b = button("copy_key", () => copy(s.secret, b), "t");
    show(t("scan_title"), steps, 0, el("p", { text: t("scan_text") }),
        el("div", { cls: "scan" }, s.qr.length ? picture(s.qr) : null, el("div", {}, el("label", { cls: "f", text: t("key") }),
            el("div", { cls: "key", id: "secret", text: s.secret.replace(/(.{4})(?=.)/g, "$1 ") }), b)),
        el("div", { cls: "row" }, button("next", go), button("cancel", cancel, "q")));
}

/* send: gets the code, answers null or the error */
function showConfirm(steps, send, back, last) {
    const c = codeField();
    const say = show(t("confirm_title"), steps, 1, el("p", { text: t("confirm_text") }), form(async () => {
        if (!c.input.value.trim()) { c.input.focus(); return; }
        const error = await send(c.input.value);
        if (error) {
            say(errorText(error));
            c.input.value = "";
            c.input.focus();
        }
    }, c.box, el("div", { cls: "row" }, submit(last), button("back", back, "q"))));
}

function showCodes(codes, steps, now, done) {
    const text = codes.map(c => c.replace(/^(.{7})(.{7})$/, "$1-$2"));
    const kept = check("kept", t("kept"));
    const go = button("finish", done), b = button("copy", () => copy(text.join("\n"), b), "q");
    go.disabled = true;
    kept.input.addEventListener("change", () => { go.disabled = !kept.input.checked; });
    show(t("codes_title"), steps, now, el("p", { text: t("codes_text") }),
        el("div", { cls: "codes", id: "codes" }, text.map(c => el("span", { text: c }))),
        el("div", { cls: "note", text: t("codes_note") }), kept.box,
        el("div", { cls: "row" }, go, button("print", () => window.print(), "q"), b));
}

/* the whole setup: name and password are known; done gets nothing, a new session is there */
async function setUp(user, password, keep, cancel, done) {
    const s = await ask({ action: "begin", name: user, password });
    if (s.error) { return s.error; }
    const first = () => showSecret(s, SETUP, second, cancel);
    const second = () => showConfirm(SETUP, async code => {
        const r = await ask({ action: "confirm", name: s.name, token: s.token, code, keep });
        if (r.error) { return r.error; }
        D.csrf = r.csrf;
        try {   // the web client around this page goes on with the new session
            if (window.parent !== window && "csrfToken" in window.parent) { window.parent.csrfToken = r.csrf; }
        } catch (e) { /* another site */ }
        showCodes(r.codes, SETUP, 2, done);
        return null;
    }, first, "next");
    first();
    return null;
}
