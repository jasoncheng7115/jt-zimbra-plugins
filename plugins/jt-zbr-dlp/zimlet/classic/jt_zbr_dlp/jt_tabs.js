/*
 * Classic web client: tabs that do not fit into the row of tabs move into a menu "More (n)" at its right end.
 * The same file is in every plugin that adds a tab; however many are installed, it runs once (the newest one).
 * It only arranges the page in the browser. A tab is hidden by its cell, never by its own state: a plugin or Zimbra may
 * hide a tab for a reason of its own, and that must stay as it is.
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0). ES3, ASCII only.
 */
if (!window.JtZbrTabs || window.JtZbrTabs.V < 2) {
	window.JtZbrTabs = { V: 2, on: false, away: [], hover: false };

	/* called by each plugin after its tab was made; the first call counts */
	window.JtZbrTabs.start = function() {
		var T = window.JtZbrTabs, ch, row, box, last;
		if (T.on) { return; }
		try {
			if (appCtxt.isChildWindow) { return; }
			ch = appCtxt.getAppChooser();
			row = document.getElementById("skin_tr_app");
			box = document.getElementById("skin_container_app_chooser");
			last = document.getElementById("skin_spacing_global_buttons");
			if (!ch || !ch.getItems || !row || !box || !last || last.parentNode !== row || typeof MutationObserver === "undefined") { return; }
			T.on = true;
			T.ch = ch;
			T.box = box;
			T.make(row, last);
			T.quiet();
			T.watch = new MutationObserver(T.seen);
			T.look();
			window.addEventListener("resize", T.soon, false);
			T.selected = ch.setSelected;
			ch.setSelected = T.setSelected;
			T.soon();
		} catch (e) {
			// another skin or version: the row stays as Zimbra shows it
		}
	};

	window.JtZbrTabs.look = function() {
		var T = window.JtZbrTabs;
		T.watch.observe(T.box, { childList: true, subtree: true, characterData: true, attributes: true, attributeFilter: ["style", "class"] });
	};

	/* the button at the end of the row; it looks like a tab */
	window.JtZbrTabs.make = function(row, last) {
		var T = window.JtZbrTabs, td = document.createElement("td"), b = document.createElement("div"), s = document.createElement("span");
		td.id = "JtZbrTabs";
		td.style.cssText = "display:none;white-space:nowrap;vertical-align:middle;padding:0 6px";
		b.className = "ZAppTab";
		b.style.cssText = "cursor:pointer;height:auto;margin:0;outline-offset:-2px";
		b.setAttribute("role", "button");
		b.setAttribute("aria-haspopup", "true");
		b.setAttribute("tabindex", "0");
		s.className = "ZAppTabBorder";
		s.style.cssText = "display:block;padding:0 6px;background:none;border:0";
		s.appendChild(document.createElement("span"));
		s.firstChild.className = "ZWidgetTitle";
		b.appendChild(s);
		td.appendChild(b);
		row.insertBefore(td, last);
		T.cell = td;
		T.button = b;
		T.label = s.firstChild;
		b.onmousedown = T.down;
		b.onclick = T.click;
		b.onkeydown = T.key;
		b.onmouseover = function() { T.hover = true; T.mark(); };
		b.onmouseout = function() { T.hover = false; T.mark(); };
	};

	/* a tab only changes its class when the mouse is over it, or for a notice: that needs no measuring */
	window.JtZbrTabs.seen = function(list) {
		var T = window.JtZbrTabs, i;
		for (i = 0; i < list.length; i++) {
			if (list[i].attributeName !== "class") { T.soon(); return; }
		}
		T.mark();
	};

	/* a tab in the menu that has a notice (Zimbra gives such a tab another colour): the button shows it */
	window.JtZbrTabs.told = function(tab) { return !!(tab.isAlertShown && tab.isAlertShown()); };
	window.JtZbrTabs.mark = function() {
		var T = window.JtZbrTabs, i, c = "ZAppTab" + (T.hover ? " ZHover" : ""), told = false;
		for (i = 0; i < T.away.length; i++) { told = told || T.told(T.away[i]); }
		if (told) { c += " ZAlert"; }
		if (T.button.className !== c) {
			T.button.className = c;
			T.button.firstChild.style.background = told ? "" : "none";
		}
	};

	/* Zimbra's own arrows look only when a tab is added, not when the window changes: switched off, they would hide tabs too */
	window.JtZbrTabs.quiet = function() {
		var T = window.JtZbrTabs, ids = ["moreTabsLeftContainer", "moreTabsRightContainer", "moreTabsMenu"], i, e, none = function() { };
		T.ch._checkTabOverflowAdd = T.ch._checkTabOverflowDelete = T.ch._checkArrowVisibility = none;
		for (i = 0; i < ids.length; i++) {
			e = document.getElementById(ids[i]);
			if (e) { e.style.display = "none"; }
		}
	};

	window.JtZbrTabs.setSelected = function() {
		var T = window.JtZbrTabs, r = T.selected.apply(T.ch, arguments);
		T.fit();
		return r;
	};

	/* many changes in a row are one */
	window.JtZbrTabs.soon = function() {
		var T = window.JtZbrTabs;
		if (T.timer) { return; }
		T.timer = window.setTimeout(function() { T.timer = 0; T.fit(); }, 60);
	};

	/* the cell of a tab */
	window.JtZbrTabs.wrap = function(tab) {
		var e = tab.getHtmlElement && tab.getHtmlElement(), p = e && e.parentNode;
		return p && p !== window.JtZbrTabs.box && window.JtZbrTabs.box.contains(p) ? p : null;
	};

	window.JtZbrTabs.width = function(e) {
		var r = e.getBoundingClientRect();
		return r.right - r.left;
	};

	/* which tabs have room: from the left, and always the one that is open */
	window.JtZbrTabs.fit = function() {
		var T = window.JtZbrTabs, items, list = [], away = [], i, w, room, sum = 0, open;
		try {
			items = T.ch.getItems();
			open = T.ch.getButton(T.ch._selectedId);
			for (i = 0; i < items.length; i++) {
				w = T.wrap(items[i]);
				if (w) { w.style.display = ""; }
			}
			T.cell.style.display = "none";
			for (i = 0; i < items.length; i++) {
				w = T.wrap(items[i]);
				if (w && T.width(items[i].getHtmlElement()) > 0) { list.push({ tab: items[i], cell: w, w: T.width(w) }); }
			}
			if (list.length && T.right(list[list.length - 1].cell) > T.edge()) {
				T.text(list.length);
				T.cell.style.display = "";
				room = T.edge() - list[0].cell.getBoundingClientRect().left;
				for (i = 0; i < list.length; i++) { sum += list[i].w; }
				for (i = list.length - 1; i >= 0 && sum > room; i--) {
					if (list[i].tab === open) { continue; }
					list[i].cell.style.display = "none";
					sum -= list[i].w;
					away.unshift(list[i].tab);
				}
				if (away.length) { T.text(away.length); } else { T.cell.style.display = "none"; }
			}
			T.away = away;
			T.mark();
			T.ch.adjustSize();
		} catch (e) {
			// the row stays as it is
		}
		if (T.watch) { T.watch.takeRecords(); }   // what was changed here
	};

	window.JtZbrTabs.right = function(e) { return e.getBoundingClientRect().right; };

	/* Zimbra keeps the row 30 pixels narrower than its cell */
	window.JtZbrTabs.edge = function() {
		var p = window.JtZbrTabs.box.parentNode.getBoundingClientRect();
		return p.right - 32;
	};

	window.JtZbrTabs.text = function(n) {
		var T = window.JtZbrTabs, s = String(ZmMsg.more || "More").replace(/[.\u2026\s]+$/, "") + " (" + n + ") \u25be";
		if (T.label.firstChild) { T.label.firstChild.data = s; } else { T.label.appendChild(document.createTextNode(s)); }
	};

	/* a press on the button while the menu is open closes it (the menu closes itself on the press) */
	window.JtZbrTabs.down = function() {
		var T = window.JtZbrTabs;
		T.wasOpen = !!(T.menu && T.menu.isPoppedUp()) || new Date().getTime() - (T.closed || 0) < 250;
	};
	window.JtZbrTabs.click = function() {
		var T = window.JtZbrTabs;
		if (T.wasOpen) { T.wasOpen = false; return; }
		T.open(false);
	};
	window.JtZbrTabs.key = function(ev) {
		var k = (ev || window.event).keyCode;
		if (k !== 13 && k !== 32 && k !== 40) { return true; }
		ev.preventDefault();
		ev.stopPropagation();
		window.JtZbrTabs.open(true);
		return false;
	};

	window.JtZbrTabs.open = function(byKey) {
		var T = window.JtZbrTabs, i, r, w;
		if (!T.away.length) { return; }
		if (T.menu) { T.menu.dispose(); }
		T.menu = new DwtMenu({ parent: DwtShell.getShell(window) });
		for (i = 0; i < T.away.length; i++) { T.item(T.away[i]); }
		T.menu.addPopdownListener(new AjxListener(null, T.shut));
		r = T.button.getBoundingClientRect();
		w = T.menu.getSize().x;
		T.menu.popup(0, Math.max(0, Math.min(r.left, document.documentElement.clientWidth - w - 14)), r.bottom, byKey);
		T.button.setAttribute("aria-expanded", "true");
	};

	window.JtZbrTabs.shut = function() {
		var T = window.JtZbrTabs;
		T.closed = new Date().getTime();
		T.button.setAttribute("aria-expanded", "false");
	};

	window.JtZbrTabs.words = function(tab) {
		var e = tab.getHtmlElement(), t = e.querySelector(".ZWidgetTitle") || e;
		return t.textContent;
	};

	window.JtZbrTabs.item = function(tab) {
		var T = window.JtZbrTabs, m = new DwtMenuItem({ parent: T.menu, style: DwtMenuItem.IMAGE_LEFT }), id = tab.getData(Dwt.KEY_ID);
		m.setText(AjxStringUtil.htmlEncode(T.words(tab)));
		if (T.told(tab)) { m.getHtmlElement().style.fontWeight = "bold"; }
		if (tab.getImage && tab.getImage()) { m.setImage(tab.getImage()); }
		m.addSelectionListener(new AjxListener(null, T.go, [id]));
	};

	/* as a press on the tab does it. Not through Zimbra's listener: with a menu it can take the press for the tab's close button */
	window.JtZbrTabs.go = function(id) {
		var c = appCtxt.getAppController();
		if (ZmApp.ENABLED_APPS[id]) {
			c.activateApp(id);
			if (appCtxt.zimletsPresent()) { appCtxt.getZimletMgr().notifyZimlets("onSelectApp", id); }
		} else {
			appCtxt.getAppViewMgr().pushView(id);
		}
	};
}
