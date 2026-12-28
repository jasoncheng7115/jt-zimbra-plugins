let state = null;
const REPLACE = ["step_app", "step_confirm"];

function date(ms) {
    return ms ? new Date(ms).toLocaleDateString(D.lang.replace("_", "-"), { year: "numeric", month: "2-digit", day: "2-digit" }) : t("never");
}

function closed() {
    document.title = t("settings");
    app.replaceChildren(el("div", { cls: "page" }, el("div", { cls: "prefs" }, el("h1", { text: t("settings") }), el("p", { text: t("no_session") }))));
}

function message(text) {
    app.querySelector(".bad").textContent = text;
    app.querySelector(".bad").scrollIntoView({ block: "nearest" });
}

async function load() {
    const r = await ask({ action: "status" });
    if (r.error === "session" || r.error === "csrf") { closed(); return; }
    if (r.error) {
        app.replaceChildren(el("div", { cls: "page" }, el("div", { cls: "prefs" }, el("p", { cls: "bad", role: "alert", text: errorText(r.error) }),
            button("again", load, "t"))));
        return;
    }
    state = r;
    overview();
}

/* a change; when the server wants a code first, asks for it and sends the same again */
async function change(body, done) {
    const r = await ask(body);
    if (r.error === "need_code") { needCode(() => change(body, done)); return; }
    if (r.error === "session" || r.error === "csrf") { closed(); return; }
    if (r.error) { overview(); message(errorText(r.error)); return; }
    done(r);
}

function saved(r) {
    state = r;
    overview();
}

function needCode(then) {
    const c = field("code_or_once", { cls: "once", autocomplete: "one-time-code", maxlength: "30" });
    const say = show(t("need_title"), [], 0, el("p", { text: t("need_text") }), form(async () => {
        if (!c.input.value.trim()) { c.input.focus(); return; }
        const r = await ask({ action: "code", code: c.input.value.toUpperCase() });
        if (r.error) {
            say(errorText(r.error));
            c.input.value = "";
            c.input.focus();
            return;
        }
        await then();
    }, c.box, el("div", { cls: "row" }, submit("go_on"), button("cancel", overview, "q"))));
}

function askFirst(title, text, key, run) {
    show(t(title), [], 0, el("p", { text }), el("div", { cls: "row" }, button(key, run), button("cancel", overview, "q")));
}

function begin() {
    const p = field("password", { type: "password", autocomplete: "current-password" });
    const say = show(t("setup_title"), SETUP, 0, el("p", { text: t("setup_text") }), form(async () => {
        if (!p.input.value) { p.input.focus(); return; }
        const error = await setUp(D.name, p.input.value, false, overview, load);
        if (error) {
            say(errorText(error === "auth" ? "password" : error));
            p.input.value = "";
            p.input.focus();
        }
    }, p.box, el("div", { cls: "row" }, submit("next"), button("cancel", overview, "q"))));
}

function phone() {
    change({ action: "phone" }, s => {
        const first = () => showSecret(s, REPLACE, second, overview);
        const second = () => showConfirm(REPLACE, async code => {
            const r = await ask({ action: "phoneConfirm", token: s.token, code });
            if (r.error === "need_code") { needCode(phone); return null; }
            if (r.error) { return r.error; }
            saved(r);
            return null;
        }, first, "finish");
        first();
    });
}

function newApp() {
    const n = field("app_name", { cls: "short", maxlength: "60", autocomplete: "off", autocapitalize: "sentences" });
    const say = show(t("app_title"), [], 0, el("p", { text: t("app_text") }), form(async () => {
        const name = n.input.value.trim();
        if (!name) { n.input.focus(); return; }
        if (state.apps.some(a => a.name === name)) { say(errorText("app_used")); return; }
        await change({ action: "addApp", name }, r => {
            state = r;
            const text = r.appCode.replace(/(.{4})(?=.)/g, "$1 "), b = button("copy", () => copy(r.appCode, b), "q");
            show(t("app_done_title"), [], 0, bold("app_done_text", name), el("div", { cls: "key once-shown", id: "app-code", text }),
                el("div", { cls: "note", text: t("app_done_note") }), el("div", { cls: "row" }, button("finish", overview), b));
        });
    }, n.box, el("div", { cls: "row" }, submit("create"), button("cancel", overview, "q"))));
}

function item(title, text, ...content) {
    return el("section", { cls: "item" }, el("div", {}, el("h2", { text: t(title) }), el("p", { text: t(text) })), el("div", { cls: "wide" }, content));
}

function table(heads, rows) {
    return el("table", {}, el("thead", {}, el("tr", {}, heads.map(h => el("th", { scope: "col", text: h ? t(h) : "" })))),
        el("tbody", {}, rows.map(r => el("tr", {}, r.map(c => el("td", {}, c))))));
}

function apps() {
    const rows = state.apps.map(a => [a.name, date(a.created), date(a.used), el("button", { type: "button", cls: "t", text: t("remove"),
        "aria-label": t("remove") + ": " + a.name, onclick: () => askFirst("remove_title", t("remove_text", a.name), "remove",
            () => change({ action: "removeApp", name: a.name }, saved)) })]);
    return item("apps", "apps_text", rows.length ? table(["name", "created", "used", ""], rows) : el("p", { cls: "now", text: t("apps_none") }),
        button("app_add", newApp, "t"));
}

function trusted() {
    const rows = state.trusted.map(b => {
        const [browser, system] = b.browser.split("-").map(x => x === "?" ? "" : x);
        const label = [browser, system].filter(Boolean).join(t("comma")) || t("browser_unknown");
        return [label + (b.here ? " " + t("here") : ""), date(b.expires), el("button", { type: "button", cls: "t", text: t("untrust"),
            "aria-label": t("untrust") + ": " + label, onclick: () => change({ action: "untrust", id: b.id }, saved) })];
    });
    return item("trusted", "trusted_text", rows.length ? table(["browser", "expires", ""], rows) : el("p", { cls: "now", text: t("trusted_none") }),
        rows.length > 1 ? button("untrust_all", () => change({ action: "untrustAll" }, saved), "t") : null);
}

function overview() {
    const s = state, bad = el("p", { cls: "bad", role: "alert" });
    document.title = t("settings");
    const h = el("h1", { tabindex: "-1", text: t(s.on ? "is_on" : "is_off") });
    const top = el("div", { cls: "status" }, el("div", {}, h,
        el("p", { text: t(s.on ? (s.required ? "is_on_required" : "is_on_text") : s.available ? "is_off_text" : "not_available") })),
        s.on ? (s.required ? null : button("turn_off", () => askFirst("off_title", t("off_text"), "turn_off", () => change({ action: "off" }, saved)), "q"))
            : s.available ? button("begin", begin) : null);
    const left = el("p", { cls: "now", text: t("codes_left", s.left, s.total) });
    app.replaceChildren(el("div", { cls: "page" }, el("main", { cls: "prefs" }, top, bad, s.on ? [
        item("app", "app_about", el("p", { cls: "now", text: t("app_connected") }), button("other_phone", phone, "t")),
        item("codes", "codes_about", left, button("codes_new", () => askFirst("codes_new_title", t("codes_new_text"), "codes_new",
            () => change({ action: "codes" }, r => { state = r; showCodes(r.codes, [], 0, overview); })), "t")),
        s.appsOn ? apps() : null, s.trustOn || s.trusted.length ? trusted() : null] : null)));
}

if (D.csrf) { load(); } else { closed(); }
