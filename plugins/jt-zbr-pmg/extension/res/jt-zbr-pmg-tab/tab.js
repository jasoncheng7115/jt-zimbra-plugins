/*
 * jt-zbr-pmg tab page (GET /service/extension/jt-zbr-pmg/tab): the user's PMG quarantine in a tab of its own.
 * The Modern zimlet opens it (noopener, noreferrer) when the web client's Content Security Policy does not allow PMG
 * inside the Proxmox MG tab (Zimbra 10.1.23: frame-src 'self'). It runs only for that click: the zimlet leaves a
 * one-time hand-off in localStorage ({n: 128-bit random hex, ts}) and puts the same n in the address fragment; this
 * page takes the hand-off out at once and goes on only when both match and it is at most HANDOFF_MS old. So another
 * site cannot make this page sign in to PMG by opening it. Then it gets a fresh one-time code like the tab does (POST
 * with the Zimbra session cookie and the web client's CSRF token from localStorage; never from the address) and
 * frames PMG with it (PMG takes its codes only in a frame). When the Zimbra session ends, it signs out of PMG.
 * Query: l = PMG language, t = PMG theme. Plain ES3, ASCII; no inline script, no HTML from strings.
 */
(function () {
	"use strict";
	// 1. never inside a frame (the server also sends frame-ancestors 'none' and X-Frame-Options DENY)
	if (window.top !== window.self) {
		return;
	}
	// 2. the hand-off, first of all: read and remove it (also the fragment), whatever happens next
	var HANDOFF_KEY = "jtzbrpmg-tab", HANDOFF_MS = 30000, NONCE_RE = /^[0-9a-f]{32}$/;
	var nonce = "", handoff = null, raw = null;
	try {
		nonce = String(window.location.hash || "").replace(/^#/, "");
	} catch (e) {
		nonce = "";
	}
	try {
		if (window.history && window.history.replaceState) {
			window.history.replaceState(null, "", window.location.pathname + window.location.search);
		}
	} catch (e) { /* keep going */ }
	try {
		raw = window.localStorage.getItem(HANDOFF_KEY);
		window.localStorage.removeItem(HANDOFF_KEY);
	} catch (e) {
		raw = null;
	}
	try {
		handoff = raw ? JSON.parse(raw) : null;
	} catch (e) {
		handoff = null;
	}
	var now = new Date().getTime();
	var handoffOk = NONCE_RE.test(nonce) && handoff !== null && typeof handoff === "object" && handoff.n === nonce
		&& typeof handoff.ts === "number" && now - handoff.ts >= 0 && now - handoff.ts <= HANDOFF_MS;

	var ENDPOINT = "/service/extension/jt-zbr-pmg";
	var SSO_URL_RE = /^https:\/\/[A-Za-z0-9.\-]+(:\d+)?\/sso\?c=[0-9a-f]{64}$/;
	var LOGOUT_URL_RE = /^https:\/\/[A-Za-z0-9.\-]+(:\d+)?\/logout$/;
	var SESSION_CHECK_MS = 5 * 60000;
	var TEXT = {
		en: { signing: "Signing in to Proxmox Mail Gateway...",
			again: "Please open the quarantine again from the Proxmox MG tab in Zimbra.",
			noSession: "Your Zimbra session was not found or has ended. Sign in to Zimbra again, then open the quarantine from the Proxmox MG tab.",
			failed: "Could not sign in to Proxmox Mail Gateway ({0}). Close this tab and try again from the Proxmox MG tab.",
			blocked: "This page cannot show the PMG quarantine either (Content Security Policy).",
			ended: "Your Zimbra session has ended or this account may no longer use the quarantine, so you were signed out of Proxmox Mail Gateway as well." },
		zh_TW: { signing: "\u6b63\u5728\u767b\u5165 Proxmox Mail Gateway...",
			again: "\u8acb\u5f9e Zimbra \u7684\u300cProxmox MG\u300d\u9801\u7c64\u91cd\u65b0\u958b\u555f\u9694\u96e2\u5340\u3002",
			noSession: "\u627e\u4e0d\u5230 Zimbra \u7684\u767b\u5165\u5de5\u4f5c\u968e\u6bb5\uff0c\u6216\u5df2\u7d93\u7d50\u675f\u3002\u8acb\u91cd\u65b0\u767b\u5165 Zimbra\uff0c\u518d\u5f9e\u300cProxmox MG\u300d\u9801\u7c64\u958b\u555f\u9694\u96e2\u5340\u3002",
			failed: "\u7121\u6cd5\u767b\u5165 Proxmox Mail Gateway ({0})\u3002\u8acb\u95dc\u9589\u9019\u500b\u5206\u9801\uff0c\u518d\u5f9e\u300cProxmox MG\u300d\u9801\u7c64\u91cd\u8a66\u3002",
			blocked: "\u9019\u500b\u9801\u9762\u4e5f\u7121\u6cd5\u986f\u793a PMG \u9694\u96e2\u5340 (Content Security Policy)\u3002",
			ended: "Zimbra \u7684\u767b\u5165\u5de5\u4f5c\u968e\u6bb5\u5df2\u7d93\u7d50\u675f\uff0c\u6216\u9019\u500b\u5e33\u865f\u5df2\u4e0d\u80fd\u518d\u4f7f\u7528\u9694\u96e2\u5340\uff0c\u56e0\u6b64\u4e5f\u5df2\u767b\u51fa Proxmox Mail Gateway\u3002" },
		ja: { signing: "Proxmox Mail Gateway \u306b\u30b5\u30a4\u30f3\u30a4\u30f3\u3057\u3066\u3044\u307e\u3059...",
			again: "Zimbra \u306e\u300cProxmox MG\u300d\u30bf\u30d6\u304b\u3089\u9694\u96e2\u3092\u3082\u3046\u4e00\u5ea6\u958b\u3044\u3066\u304f\u3060\u3055\u3044\u3002",
			noSession: "Zimbra \u306e\u30bb\u30c3\u30b7\u30e7\u30f3\u304c\u898b\u3064\u304b\u3089\u306a\u3044\u304b\u3001\u7d42\u4e86\u3057\u3066\u3044\u307e\u3059\u3002Zimbra \u306b\u3082\u3046\u4e00\u5ea6\u30b5\u30a4\u30f3\u30a4\u30f3\u3057\u3066\u304b\u3089\u3001\u300cProxmox MG\u300d\u30bf\u30d6\u304b\u3089\u9694\u96e2\u3092\u958b\u3044\u3066\u304f\u3060\u3055\u3044\u3002",
			failed: "Proxmox Mail Gateway \u306b\u30b5\u30a4\u30f3\u30a4\u30f3\u3067\u304d\u307e\u305b\u3093\u3067\u3057\u305f\uff08{0}\uff09\u3002\u3053\u306e\u30bf\u30d6\u3092\u9589\u3058\u3066\u3001\u300cProxmox MG\u300d\u30bf\u30d6\u304b\u3089\u3082\u3046\u4e00\u5ea6\u304a\u8a66\u3057\u304f\u3060\u3055\u3044\u3002",
			blocked: "\u3053\u306e\u30da\u30fc\u30b8\u3067\u3082 PMG \u9694\u96e2\u30a8\u30ea\u30a2\u3092\u8868\u793a\u3067\u304d\u307e\u305b\u3093\uff08Content Security Policy\uff09\u3002",
			ended: "Zimbra \u306e\u30bb\u30c3\u30b7\u30e7\u30f3\u304c\u7d42\u4e86\u3057\u305f\u304b\u3001\u3053\u306e\u30a2\u30ab\u30a6\u30f3\u30c8\u3067\u9694\u96e2\u3092\u4f7f\u3048\u306a\u304f\u306a\u3063\u305f\u305f\u3081\u3001Proxmox Mail Gateway \u304b\u3089\u3082\u30b5\u30a4\u30f3\u30a2\u30a6\u30c8\u3057\u307e\u3057\u305f\u3002" }
	};

	function param(name, re) {
		var m = new RegExp("[?&]" + name + "=([^&#]{0,40})(&|$)").exec(window.location.search || "");
		var v = "";
		if (m) {
			try {
				v = decodeURIComponent(m[1]);
			} catch (e) {
				v = "";
			}
		}
		return re.test(v) ? v : "";
	}
	var loc = param("l", /^[a-z]{2,3}(_[A-Z]{2,3})?$/);
	var theme = param("t", /^[a-z]{1,10}(-[a-z]{1,10}){0,5}$/);
	var lang = /^zh_(TW|HK|MO)/.test(loc) ? "zh_TW" : /^ja/.test(loc) ? "ja" : "en";
	var T = TEXT[lang];
	var msg = document.getElementById("msg");
	document.documentElement.lang = lang === "zh_TW" ? "zh-TW" : lang;
	if (theme === "proxmox-dark") {
		document.documentElement.className = "dark";
	}

	function show(text, isError) {
		msg.className = "msg" + (isError ? " err" : "");
		msg.setAttribute("role", isError ? "alert" : "status");
		msg.style.display = "";
		while (msg.firstChild) {
			msg.removeChild(msg.firstChild);
		}
		msg.appendChild(document.createTextNode(text));
	}

	if (!handoffOk) {
		show(T.again, true);
		return;
	}
	// the web client's own token (localStorage, same origin); nothing else is accepted
	var token = "";
	try {
		token = window.localStorage.getItem("csrfToken") || "";
	} catch (e) {
		token = "";
	}
	if (!token) {
		show(T.noSession, true);
		return;
	}

	function post(body, done) {
		try {   // the web client renews its token now and then: always the current one
			token = window.localStorage.getItem("csrfToken") || token;
		} catch (e) { /* keep the last one */ }
		var xhr = new XMLHttpRequest();
		xhr.open("POST", ENDPOINT, true);
		xhr.timeout = 20000;
		xhr.setRequestHeader("Content-Type", "application/json");
		xhr.setRequestHeader("X-Zimbra-Csrf-Token", token);
		xhr.setRequestHeader("X-JtZbrPmg", "1");
		xhr.onreadystatechange = function () {
			if (xhr.readyState !== 4) {
				return;
			}
			var data = null;
			try {
				data = JSON.parse(xhr.responseText);
			} catch (e) {
				data = null;
			}
			done(xhr.status, data);
		};
		xhr.send(JSON.stringify(body));
	}

	var frame = null, logoutUrl = "", watch = 0;
	function dropFrame() {
		if (frame && frame.parentNode) {
			frame.parentNode.removeChild(frame);
		}
		frame = null;
	}
	window.addEventListener("securitypolicyviolation", function (e) {
		var d = String(e.effectiveDirective || e.violatedDirective || "");
		if (e.isTrusted !== false && frame && d.indexOf("frame-src") === 0 && (!e.disposition || e.disposition === "enforce")) {
			dropFrame();
			show(T.blocked, true);
		}
	}, false);

	// the Zimbra session ended (signed out, expired) or the account may no longer use the plugin: sign out of PMG
	// too, like the tab does, and drop the frame
	function checkSession() {
		post({ action: "info" }, function (status, data) {
			if (data && typeof data.logout === "string" && LOGOUT_URL_RE.test(data.logout)) {
				logoutUrl = data.logout;
			}
			// 401: the Zimbra session ended; 403 account / not_enabled: the account was locked or lost the plugin
			if (status === 401 || (status === 403 && data && (data.error === "account" || data.error === "not_enabled"))) {
				window.clearInterval(watch);
				try {
					if (logoutUrl && navigator.sendBeacon) {
						navigator.sendBeacon(logoutUrl);
					}
				} catch (e) { /* the frame is dropped anyway: PMG's own sign-in expires */ }
				dropFrame();
				show(T.ended, true);
			}
		});
	}

	show(T.signing, false);
	post({ action: "sso" }, function (status, data) {
		var url = data && typeof data.url === "string" ? data.url : "";
		if (status !== 200 || !SSO_URL_RE.test(url)) {
			show(status === 401 ? T.noSession : T.failed.replace("{0}", String(status || "-")), true);
			return;
		}
		if (loc) {
			url += "&l=" + loc;
		}
		url += "&t=" + (theme || "crisp");
		frame = document.createElement("iframe");
		frame.className = "frame";
		frame.title = "Proxmox MG";
		frame.setAttribute("referrerpolicy", "no-referrer");
		// as in the tab: PMG may run scripts, forms, pop-ups and downloads in its own origin, not navigate this page
		frame.setAttribute("sandbox", "allow-scripts allow-same-origin allow-forms allow-popups allow-downloads");
		frame.src = url;
		document.body.appendChild(frame);
		checkSession();   // also learns the sign-out address
		watch = window.setInterval(checkSession, SESSION_CHECK_MS);
	});
}());
