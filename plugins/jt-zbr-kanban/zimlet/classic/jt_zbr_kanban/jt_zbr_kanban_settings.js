/*
 * jt-zbr-kanban Classic: settings dialog (inside the page) - column order, hidden columns, the status a card gets
 * when it is dropped in a column, and how many days the done column shows. Saved as the zimlet user property "prefs".
 */

JtKb.ENTER_STATUSES = ["", "INPR", "WAITING", "DEFERRED"];

JtKb.prototype._openSettings = function() {
	if (this._settingsEl) {
		return;
	}
	var me = this;
	var work = JtKb.copy(this._prefs);
	// every list (also hidden and broken ones) in the current order
	var all = this._data.columns, order = [], seen = {}, i;
	var visible = JtKanban.orderColumns(all, { order: work.order, hidden: [] });
	for (i = 0; i < visible.length; i++) {
		order.push(visible[i]);
		seen[visible[i].id] = true;
	}
	for (i = 0; i < all.length; i++) {
		if (!seen[all[i].id]) {
			order.push(all[i]);
		}
	}

	var overlay = this._settingsEl = JtKb.add(this._root, JtKb.el("div", "JtKb-overlay"));
	var dlg = JtKb.add(overlay, JtKb.el("div", "JtKb-dialog JtKb-settings"));
	dlg.setAttribute("role", "dialog");
	dlg.setAttribute("aria-modal", "true");
	dlg.setAttribute("aria-label", this._m("settingsTitle"));
	JtKb.add(dlg, JtKb.el("h2", null, this._m("settingsTitle")));
	JtKb.add(dlg, JtKb.el("p", "JtKb-hint", this._m("settingsIntro")));

	var table = JtKb.add(dlg, JtKb.el("table", "JtKb-setTable"));
	var thead = JtKb.add(table, JtKb.el("thead"));
	var hr = JtKb.add(thead, JtKb.el("tr"));
	JtKb.add(hr, JtKb.el("th", null, this._m("setOrder")));
	JtKb.add(hr, JtKb.el("th", null, this._m("setShow")));
	JtKb.add(hr, JtKb.el("th", null, this._m("setList")));
	JtKb.add(hr, JtKb.el("th", null, this._m("setEnterStatus")));
	var tbody = JtKb.add(table, JtKb.el("tbody"));

	var renderRows = function() {
		JtKb.clear(tbody);
		for (var r = 0; r < order.length; r++) {
			(function(col, idx) {
				var tr = JtKb.add(tbody, JtKb.el("tr", col.broken ? "JtKb-setBroken" : null));
				tr.setAttribute("data-col", String(col.id));
				var td = JtKb.add(tr, JtKb.el("td", "JtKb-setMove"));
				var up = me._button(td, null, "JtKb-iconBtn JtKb-up", "JtKb-i-up", function() {
					order.splice(idx, 1);
					order.splice(idx - 1, 0, col);
					renderRows();
				});
				up.title = me._m("moveUp");
				up.setAttribute("aria-label", me._m("moveUp") + ": " + (col.name || ""));
				up.disabled = idx === 0;
				var dn = me._button(td, null, "JtKb-iconBtn JtKb-down", "JtKb-i-down", function() {
					order.splice(idx, 1);
					order.splice(idx + 1, 0, col);
					renderRows();
				});
				dn.title = me._m("moveDown");
				dn.setAttribute("aria-label", me._m("moveDown") + ": " + (col.name || ""));
				dn.disabled = idx === order.length - 1;

				td = JtKb.add(tr, JtKb.el("td"));
				var cb = JtKb.add(td, document.createElement("input"));
				cb.type = "checkbox";
				cb.className = "JtKb-setShowCb";
				cb.checked = JtKb.indexOf(work.hidden, col.id) < 0;
				cb.setAttribute("aria-label", me._m("setShow") + ": " + (col.name || ""));
				cb.onchange = function() {
					var at = JtKb.indexOf(work.hidden, col.id);
					if (cb.checked && at >= 0) {
						work.hidden.splice(at, 1);
					} else if (!cb.checked && at < 0) {
						work.hidden.push(col.id);
					}
				};

				td = JtKb.add(tr, JtKb.el("td", "JtKb-setName"));
				JtKb.add(td, JtKb.el("span", null, col.name || ""));
				if (col.shared === "sharedIn") {
					JtKb.add(td, JtKb.el("span", "JtKb-setOwner", me._ownerName(col.owner)));
				}
				if (col.broken) {
					JtKb.add(td, JtKb.el("span", "JtKb-setOwner JtKb-err", me._m("brokenShort")));
				} else if (col.readOnly) {
					JtKb.add(td, JtKb.el("span", "JtKb-setOwner", me._m("readOnly")));
				}

				td = JtKb.add(tr, JtKb.el("td"));
				var sel = JtKb.add(td, document.createElement("select"));
				sel.className = "JtKb-setEnter";
				sel.setAttribute("aria-label", me._m("setEnterStatus") + ": " + (col.name || ""));
				for (var s = 0; s < JtKb.ENTER_STATUSES.length; s++) {
					var st = JtKb.ENTER_STATUSES[s];
					var o = JtKb.add(sel, JtKb.el("option", null, st ? me._m("status_" + st) : me._m("enterNone")));
					o.value = st;
				}
				sel.value = work.enterStatus[col.id] || "";
				sel.disabled = !!col.broken || !!col.readOnly;
				sel.onchange = function() {
					if (sel.value) {
						work.enterStatus[col.id] = sel.value;
					} else {
						delete work.enterStatus[col.id];
					}
				};
			})(order[r], r);
		}
	};
	renderRows();

	var pd = JtKb.add(dlg, JtKb.el("label", "JtKb-setDays"));
	JtKb.add(pd, JtKb.el("span", null, this._m("progressDisplay")));
	var psel = JtKb.add(pd, document.createElement("select"));
	psel.className = "JtKb-setProgress";
	for (i = 0; i < JtKb.PROGRESS_STYLES.length; i++) {
		var po = JtKb.add(psel, JtKb.el("option", null, this._m("progress_" + JtKb.PROGRESS_STYLES[i])));
		po.value = JtKb.PROGRESS_STYLES[i];
	}
	psel.value = work.progressStyle || "barNumber";
	var dd = JtKb.add(dlg, JtKb.el("label", "JtKb-setDays"));
	JtKb.add(dd, JtKb.el("span", null, this._m("setDoneDays")));
	var days = JtKb.add(dd, document.createElement("input"));
	days.type = "number";
	days.min = "1";
	days.max = "365";
	days.className = "JtKb-setDaysInput";
	days.value = String(work.doneDays);
	JtKb.add(dd, JtKb.el("span", "JtKb-hint", this._m("setDoneDaysHint")));
	var err = JtKb.add(dlg, JtKb.el("div", "JtKb-fieldErr"));
	err.setAttribute("role", "alert");

	var foot = JtKb.add(dlg, JtKb.el("div", "JtKb-dlgFoot"));
	this._button(foot, this._m("setReset"), "JtKb-linkBtn JtKb-setResetBtn", null, function() {
		work.order = [];
		work.hidden = [];
		work.enterStatus = {};
		days.value = "14";
		psel.value = "barNumber";
		order = JtKanban.orderColumns(all, { order: [], hidden: [] });
		renderRows();
	});
	JtKb.add(foot, JtKb.el("span", "JtKb-filler"));
	this._button(foot, this._m("cancel"), "JtKb-btn JtKb-setCancel", null, function() {
		me._closeSettings();
	});
	var save = this._button(foot, this._m("save"), "JtKb-btn JtKb-primary JtKb-setSave", null, function() {
		var n = parseInt(days.value, 10);
		if (!(n >= 1 && n <= 365)) {
			JtKb.setText(err, me._m("setDoneDaysErr"));
			days.focus();
			return;
		}
		work.doneDays = n;
		work.progressStyle = psel.value;
		work.order = [];
		for (var j = 0; j < order.length; j++) {
			work.order.push(order[j].id);
		}
		save.disabled = true;
		me._prefs = work;
		me._savePrefs(function() {
			me._closeSettings();
			me._toast(me._m("settingsSaved"));
		});
		me.refresh();
	});
	overlay.onkeydown = function(ev) {
		if ((ev || window.event).keyCode === 27) {
			me._closeSettings();
			return false;
		}
		return true;
	};
	save.focus();
};

JtKb.prototype._closeSettings = function() {
	if (this._settingsEl && this._settingsEl.parentNode) {
		this._settingsEl.parentNode.removeChild(this._settingsEl);
	}
	this._settingsEl = null;
};
