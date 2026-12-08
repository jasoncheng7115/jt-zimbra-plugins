/*
 * jt-zbr-kanban Classic: tag picker - a small popup menu listing tags with their colour (dot + name), used by the
 * toolbar tag filter and the side panel's "add tag". Arrow keys move, Enter picks, Esc or a click outside closes;
 * a search box appears when there are many tags. Tag names are only added as text.
 */

JtKb.MENU_SEARCH_FROM = 8;

/*
 * opts = { items: [{ id, name, color|null, plain: true (no dot) }], selected: id, onPick: function(id), label }
 */
JtKb.prototype._openTagMenu = function(anchor, opts) {
	var me = this;
	this._closeTagMenu();
	var menu = this._menuEl = JtKb.add(this._root, JtKb.el("div", "JtKb-menu"));
	this._menuAnchor = anchor;
	anchor.setAttribute("aria-expanded", "true");
	menu.setAttribute("role", "listbox");
	if (opts.label) {
		menu.setAttribute("aria-label", opts.label);
	}
	var search = null;
	if (opts.items.length >= JtKb.MENU_SEARCH_FROM) {
		search = JtKb.add(menu, document.createElement("input"));
		search.type = "search";
		search.className = "JtKb-menuSearch";
		search.placeholder = this._m("tagSearch");
		search.setAttribute("aria-label", this._m("tagSearch"));
	}
	var list = JtKb.add(menu, JtKb.el("div", "JtKb-menuList"));
	var active = -1, shown = [];
	var render = function() {
		JtKb.clear(list);
		shown = [];
		var q = search ? JtKb.trim(search.value).toLowerCase() : "";
		for (var i = 0; i < opts.items.length; i++) {
			var it = opts.items[i];
			if (q && String(it.name || "").toLowerCase().indexOf(q) < 0) {
				continue;
			}
			var row = JtKb.add(list, JtKb.el("div", "JtKb-menuItem" + (String(it.id) === String(opts.selected) ? " JtKb-menuSel" : "")));
			row.setAttribute("role", "option");
			row.setAttribute("data-tag", String(it.id));
			row.setAttribute("aria-selected", String(it.id) === String(opts.selected) ? "true" : "false");
			if (!it.plain) {
				var dot = JtKb.add(row, JtKb.el("span", "JtKb-tagDot"));
				dot.style.backgroundColor = JtKb.rgbStr(JtKb.tagRgb(it.color));
			}
			JtKb.add(row, JtKb.el("span", "JtKb-menuName", it.name || ""));
			shown.push({ el: row, id: it.id });
		}
		if (!shown.length) {
			JtKb.add(list, JtKb.el("div", "JtKb-menuEmpty", me._m("noMatch")));
		}
		active = shown.length ? 0 : -1;
		for (var k = 0; k < shown.length; k++) {
			if (String(shown[k].id) === String(opts.selected)) {
				active = k;
			}
		}
		mark();
	};
	var mark = function() {
		for (var k = 0; k < shown.length; k++) {
			JtKb.toggleClass(shown[k].el, "JtKb-menuActive", k === active);
		}
		if (active >= 0 && shown[active].el.scrollIntoView) {
			shown[active].el.scrollIntoView({ block: "nearest" });
		}
	};
	var pick = function(id) {
		me._closeTagMenu();
		if (anchor && anchor.focus) {
			anchor.focus();
		}
		opts.onPick(id);
	};
	list.onmousedown = function(ev) {
		var row = JtKb.closest((ev || window.event).target, "JtKb-menuItem", list);
		if (row) {
			pick(row.getAttribute("data-tag"));
		}
		return false;
	};
	menu.onkeydown = function(ev) {
		ev = ev || window.event;
		var k = ev.keyCode;
		if (k === 40 || k === 38) {
			if (shown.length) {
				active = (active + (k === 40 ? 1 : -1) + shown.length) % shown.length;
				mark();
			}
			return false;
		}
		if (k === 13) {
			if (active >= 0) {
				pick(shown[active].id);
			}
			return false;
		}
		if (k === 27) {
			me._closeTagMenu();
			if (anchor && anchor.focus) {
				anchor.focus();
			}
			return false;
		}
		return true;
	};
	if (search) {
		search.oninput = render;
	}
	render();
	// below the anchor, kept inside the window
	var r = anchor.getBoundingClientRect(), vw = window.innerWidth, vh = window.innerHeight;
	var x = Math.min(r.left, vw - menu.offsetWidth - 8), y = r.bottom + 4;
	if (y + menu.offsetHeight > vh - 8) {
		y = Math.max(8, r.top - menu.offsetHeight - 4);
	}
	menu.style.left = Math.max(8, Math.round(x)) + "px";
	menu.style.top = Math.round(y) + "px";
	menu.tabIndex = -1;
	(search || menu).focus();
	this._menuOutside = function(ev) {
		if (me._menuEl && !me._menuEl.contains(ev.target) && ev.target !== anchor && !anchor.contains(ev.target)) {
			me._closeTagMenu();
		}
	};
	document.addEventListener("mousedown", this._menuOutside, true);
};

JtKb.prototype._closeTagMenu = function() {
	if (this._menuOutside) {
		document.removeEventListener("mousedown", this._menuOutside, true);
		this._menuOutside = null;
	}
	if (this._menuEl && this._menuEl.parentNode) {
		this._menuEl.parentNode.removeChild(this._menuEl);
	}
	this._menuEl = null;
	if (this._menuAnchor) {
		this._menuAnchor.setAttribute("aria-expanded", "false");
		this._menuAnchor = null;
	}
};

/* a menu button: a second click on the same button closes its menu; another button's menu is replaced */
JtKb.prototype._menuOpenFor = function(anchor) {
	return !!this._menuEl && this._menuAnchor === anchor;
};
