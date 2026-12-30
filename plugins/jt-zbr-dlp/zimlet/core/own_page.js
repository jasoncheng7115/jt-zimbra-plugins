/* the own page: sign-in with Zimbra's own request, then the same page as in the web client */
var app = document.getElementById("app"), ui = JtDlpUi, h = ui.h, URL_ = "/service/extension/jt-zbr-dlp";
function text(key, values) {
  var s = D.t[key] === undefined ? key : D.t[key], k;
  for (k in values || {}) { s = s.split("{" + k + "}").join(values[k]); }
  return s;
}
function send(body) {
  return fetch(URL_, { method: "POST", credentials: "same-origin", body: JSON.stringify(body), headers: { "Content-Type": "application/json", "X-JtZbrDlp": "1", "X-Zimbra-Csrf-Token": D.csrf || "" } });
}
function post(body, done) {
  send(body).then(r => r.json().then(a => done(r.ok ? 0 : r.status, a))).catch(() => done(500, null));
}
function file(body, name, done) {
  send(body).then(r => { if (!r.ok) { throw new Error(); } return r.blob(); }).then(b => {
    const a = h("a", "", document.body), u = window.URL.createObjectURL(b);
    a.href = u; a.download = name; a.click(); a.remove();
    setTimeout(() => window.URL.revokeObjectURL(u), 60000);
    done(true);
  }).catch(() => done(false));
}
async function soap(name, body, csrf) {   // Zimbra wants the token as an HTTP header
  body._jsns = "urn:zimbraAccount";
  try {
    const r = await fetch("/service/soap/" + name, { method: "POST", credentials: "same-origin", headers: Object.assign({ "Content-Type": "application/soap+xml; charset=utf-8" }, csrf ? { "X-Zimbra-Csrf-Token": csrf } : {}),
      body: JSON.stringify({ Header: { context: { _jsns: "urn:zimbra", format: { type: "js" }, authTokenControl: { voidOnExpired: true }, userAgent: { name: "jt-zbr-dlp" } } }, Body: { [name]: body } }) });
    const b = (await r.json()).Body;
    return b.Fault ? { error: b.Fault.Detail.Error.Code } : { ok: b[name.replace("Request", "Response")] };
  } catch (e) { return { error: "network" }; }
}
const value = x => { const v = Array.isArray(x) ? x[0] : x; return v && typeof v === "object" ? v._content : v; };
const yes = x => ["true", "1"].includes(String(value(x)));

function frame() {
  const dark = window.matchMedia("(prefers-color-scheme: dark)").matches;
  document.documentElement.className = dark ? "dark" : "";
  ui.empty(app);
  document.title = text("label");
  const b = h("div", "JtDlp" + (dark ? " JtDlp-dark" : ""), app), top = h("div", "JtDlp-row", b);
  h("h1", "", top, text("label"));
  return [b, top];
}
function field(parent, key, type, auto) {
  const l = h("label", "JtDlp-field", parent, text(key)), i = h("input", "", l);
  i.type = type; i.autocomplete = auto; i.spellcheck = false; i.setAttribute("autocapitalize", "none");
  return i;
}
function signIn(message) {
  const [b] = frame(), f = h("form", "JtDlp-case JtDlp-login", b);
  let token = "", c = null;
  h("h2", "", f, text("signTitle"));
  h("p", "", f, text("signText"));
  const say = h("p", "JtDlp-warn", f), user = field(f, "account", "text", "username"), pass = field(f, "password", "password", "current-password"), more = h("div", "", f);
  const tell = t => { say.textContent = t || ""; say.hidden = !t; };
  tell(message);
  const go = ui.button(h("div", "JtDlp-row", f), text("signIn"), "signIn", null, "JtDlp-pri");
  go.type = "submit";
  user.focus();
  f.onsubmit = async e => {
    e.preventDefault();
    if (!user.value.trim() || !pass.value || c && !c.value.trim()) { return; }
    go.disabled = true;
    const q = { account: { by: "name", _content: user.value.trim() }, virtualHost: { _content: location.hostname }, csrfTokenSecured: "1" };
    if (c) { q.authToken = { _content: token }; q.twoFactorCode = { _content: c.value.replace(/[\s-]/g, "") }; } else { q.password = { _content: pass.value }; }
    const r = await soap("AuthRequest", q);
    go.disabled = false;
    if (r.ok && yes(r.ok.twoFactorAuthRequired)) {
      token = value(r.ok.authToken);
      c = field(more, "code", "text", "one-time-code");
      user.readOnly = pass.readOnly = true;
      tell("");
      c.focus();
    } else if (r.ok && !yes(r.ok.resetPassword)) {
      location.reload();
    } else if (r.error === "account.AUTH_FAILED" || r.error === "account.TWO_FACTOR_AUTH_FAILED") {
      if (c && r.error === "account.AUTH_FAILED") { signIn(text("signBad")); return; }
      tell(text(c ? "signCode" : "signBad"));
      (c || pass).value = "";
      (c || pass).focus();
    } else {
      tell(text(r.error === "network" ? "failed" : "signElse"));
    }
  };
}
function main() {
  const [b, top] = frame(), q = new URLSearchParams(location.search), id = q.get("case") || "";
  h("span", "JtDlp-gap", top);
  h("span", "JtDlp-mut", top, D.name);
  ui.button(top, text("signOut"), "signOut", async () => { await soap("EndSessionRequest", { logoff: "1" }, D.csrf); location.reload(); });
  h("p", "", b, text("intro"));
  new ui.Page(h("div", "", b), { text, locale: D.lang, post, file, onSession: () => signIn(text("error_session")), open: /^[a-z0-9]{20}$/.test(id) ? { id, server: q.get("server") || "" } : null });
}
if (D.name && D.csrf) { main(); } else { signIn(); }
