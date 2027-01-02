const LOGIN = ["step_password", "step_code"];
const login = { user: "", password: "", keep: false, days: 0, token: "" };

/* Zimbra's own request: {ok: answer} or {error, detail} */
async function soap(name, body) {
    body._jsns = "urn:zimbraAccount";
    try {
        const r = await fetch("/service/soap/" + name, { method: "POST", credentials: "same-origin",
            headers: { "Content-Type": "application/soap+xml; charset=utf-8" },
            body: JSON.stringify({ Header: { context: { _jsns: "urn:zimbra", format: { type: "js" },
                authTokenControl: { voidOnExpired: true },   // the cookie of a session that is over must not stop a new login
                userAgent: { name: "jt-zbr-2fa" } } },
                Body: { [name]: body } }) });
        const b = (await r.json()).Body;
        if (b.Fault) { return { error: b.Fault.Detail.Error.Code, detail: b.Fault.Detail.Error.a || [] }; }
        return { ok: b[name.replace("Request", "Response")] };
    } catch (e) {
        return { error: "network" };
    }
}

/* Zimbra writes a value as itself, as {_content} or as a list of these */
function value(x) {
    const v = Array.isArray(x) ? x[0] : x;
    return v && typeof v === "object" ? v._content : v;
}

const yes = x => ["true", "1"].includes(String(value(x)));
const ERRORS = { "account.AUTH_FAILED": "auth", "account.TWO_FACTOR_AUTH_FAILED": "code", "account.MAINTENANCE_MODE": "inactive",
    "account.ACCOUNT_INACTIVE": "inactive", "service.AUTH_EXPIRED": "expired", "account.AUTH_EXPIRED": "expired", network: "network",
    "service.TEMPORARILY_UNAVAILABLE": "directory",
    "account.PASSWORD_LOCKED": "password_locked", "account.PASSWORD_CHANGE_TOO_SOON": "password_soon",
    "account.PASSWORD_RECENTLY_USED": "password_used", "account.INVALID_PASSWORD": "password_rules" };

/* Where the person wanted to go is in the address of this page. "client": the open source edition has only the Classic web
   client, but without this word Zimbra logs people with a small screen out again. */
function open() {
    const q = new URLSearchParams(location.search);
    ["loginOp", "ignoreLoginURL", "theme", "sso"].forEach(k => q.delete(k));
    q.set("client", "advanced");
    login.password = "";
    show(t("open_title"), LOGIN, 2, el("p", { text: t("open_text") }));
    location.replace("/?" + q);
}

async function sendPassword() {
    return answered(await soap("AuthRequest", { account: { by: "name", _content: login.user }, password: { _content: login.password },
        virtualHost: { _content: location.hostname }, csrfTokenSecured: "1", persistAuthTokenCookie: login.keep ? "1" : "0" }));
}

/* what comes next; or the error for the page that is shown */
async function answered(r) {
    if (r.ok && yes(r.ok.twoFactorAuthRequired)) {
        login.token = value(r.ok.authToken);
        login.days = Number(r.ok.jtTrustDays || 0);
        code(false);
    } else if (r.ok && yes(r.ok.resetPassword)) {
        login.token = value(r.ok.authToken);
        newPassword();
    } else if (r.ok) {
        open();
    } else if (r.error === "account.CHANGE_PASSWORD") {
        login.token = "";
        newPassword();
    } else if (r.error === "account.TWO_FACTOR_SETUP_REQUIRED") {
        const error = await setUp(login.user, login.password, login.keep, start, open);
        return error ? errorText(error) : null;
    } else {
        return errorText(ERRORS[r.error] || "internal");
    }
    return null;
}

function start() {
    login.password = "";
    login.token = "";
    password();
}

function password(message) {
    const u = field("user", { autocomplete: "username", value: login.user, inputmode: "email" });
    const p = field("password", { type: "password", autocomplete: "current-password" });
    const k = check("keep", t("keep"));
    k.input.checked = login.keep;
    const say = show(t("login_title"), LOGIN, 0, el("p", { text: t("login_text") }), form(async () => {
        const empty = [u.input, p.input].find(i => !i.value.trim());
        if (empty) { empty.focus(); return; }
        login.user = u.input.value.trim();
        login.password = p.input.value;
        login.keep = k.input.checked;
        const error = await sendPassword();
        if (error) {
            say(error);
            p.input.value = "";
            p.input.focus();
        }
    }, u.box, p.box, k.box, el("div", { cls: "row" }, submit("next"), D.forgot ? el("a", { href: "/?ignoreLoginURL=1", text: t("forgot") }) : null)));
    say(message);
    if (login.user) { p.input.focus(); }
}

function code(once) {
    const c = once ? field("once", { cls: "once", autocomplete: "off", autocapitalize: "characters", maxlength: "30" }) : codeField();
    const trust = check("trust", t("trust", login.days));
    const say = show(t(once ? "once_title" : "code_title"), LOGIN, 1, once ? el("p", { text: t("once_text") }) : bold("code_text", login.user), form(async () => {
        const text = c.input.value.replace(/[\s-]/g, "").toUpperCase();
        if (!text) { c.input.focus(); return; }
        const r = await soap("AuthRequest", { account: { by: "name", _content: login.user }, virtualHost: { _content: location.hostname },
            authToken: { _content: login.token }, twoFactorCode: { _content: text }, csrfTokenSecured: "1",
            persistAuthTokenCookie: login.keep ? "1" : "0", deviceTrusted: trust.input.checked ? "1" : "0" });
        if (["account.AUTH_FAILED", "account.AUTH_EXPIRED", "service.AUTH_EXPIRED"].includes(r.error)) {   // the first step is too old
            login.password = "";
            password(t("error_expired"));
            return;
        }
        const error = await answered(r);
        if (error) {
            say(once && r.error === "account.TWO_FACTOR_AUTH_FAILED" ? t("error_once") : error);
            c.input.value = "";
            c.input.focus();
        }
    }, c.box, login.days > 0 ? trust.box : null, el("div", { cls: "row" }, submit("login"), button("other_account", () => { login.user = ""; start(); }, "q"))),
    el("div", { cls: "other" }, t(once ? "phone_here" : "no_phone") + " ", button(once ? "use_app" : "use_once", () => code(!once), "a")));
}

function rules(detail) {
    const known = { zimbraPasswordMinLength: "rule_length", zimbraPasswordMaxLength: "rule_max", zimbraPasswordMinUpperCaseChars: "rule_upper",
        zimbraPasswordMinLowerCaseChars: "rule_lower", zimbraPasswordMinNumericChars: "rule_digit", zimbraPasswordMinPunctuationChars: "rule_sign",
        zimbraPasswordMinDigitsOrPuncs: "rule_digit_sign", zimbraPasswordMinAlphaChars: "rule_letter" };
    const found = (detail || []).filter(a => known[a.n]).map(a => t(known[a.n], a._content));
    return found.length ? t("error_password_rules") + " " + found.join(" ") : t("error_password_rules");
}

function newPassword() {
    const a = field("new_password", { type: "password", autocomplete: "new-password" });
    const b = field("repeat_password", { type: "password", autocomplete: "new-password" });
    const say = show(t("change_title"), ["step_password", "step_new_password"], 1, el("p", { text: t("change_text") }), form(async () => {
        const empty = [a.input, b.input].find(i => !i.value);
        if (empty) { empty.focus(); return; }
        if (a.input.value !== b.input.value) { say(t("error_repeat")); b.input.focus(); return; }
        const body = { account: { by: "name", _content: login.user }, oldPassword: { _content: login.password }, password: { _content: a.input.value },
            virtualHost: { _content: location.hostname } };
        if (login.token) { body.authToken = { _content: login.token }; }
        const r = await soap("ChangePasswordRequest", body);
        if (r.error) {
            say(r.error === "account.INVALID_PASSWORD" ? rules(r.detail) : errorText(ERRORS[r.error] || "internal"));
            a.input.focus();
            return;
        }
        login.password = a.input.value;   // and the login begins again with it: the code is still missing
        const error = await sendPassword();
        if (error) { login.password = ""; password(error); }
    }, a.box, b.box, el("div", { cls: "row" }, submit("next"), button("cancel", start, "q"))));
}

password();
