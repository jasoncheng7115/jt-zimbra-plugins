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
	// the done column takes part in the order like a list
	var doneRow = { id: JtKb.DONE_ID, name: this._m("doneColumn"), isDone: true };
	order.splice(Math.min(this._donePosition(visible), order.length), 0, doneRow);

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
	JtKb.add(hr, JtKb.el("th", null, this._m("setExpanded")));
	if (!(work.collapsedDefault instanceof Array)) { work.collapsedDefault = []; }
	if (!(work.tagCollapsedDefault instanceof Array)) { work.tagCollapsedDefault = []; }
	if (!(work.tagHidden instanceof Array)) { work.tagHidden = []; }
	/* "Expanded by default" checkbox: list = an array of collapsed ids (checked = not in it) */
	var expandedBox = function(td, list, id, label) {
		var cb = JtKb.add(td, document.createElement("input"));
		cb.type = "checkbox";
		cb.className = "JtKb-setExpandCb";
		cb.checked = JtKb.indexOf(list, String(id)) < 0;
		cb.setAttribute("aria-label", me._m("setExpanded") + ": " + label);
		cb.onchange = function() {
			var at = JtKb.indexOf(list, String(id));
			if (cb.checked && at >= 0) {
				list.splice(at, 1);
			} else if (!cb.checked && at < 0) {
				list.push(String(id));
			}
		};
		return cb;
	};
	var tbody = JtKb.add(table, JtKb.el("tbody"));

	var renderRows = function() {
		JtKb.clear(tbody);
		for (var r = 0; r < order.length; r++) {
			(function(col, idx) {
				var tr = JtKb.add(tbody, JtKb.el("tr", col.broken ? "JtKb-setBroken" : col.isDone ? "JtKb-setDoneRow" : null));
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
				cb.checked = col.isDone ? !work.doneHidden : JtKb.indexOf(work.hidden, col.id) < 0;
				cb.setAttribute("aria-label", me._m("setShow") + ": " + (col.name || ""));
				cb.onchange = function() {
					if (col.isDone) {
						work.doneHidden = !cb.checked;
						return;
					}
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

				if (col.isDone) {   // no "status when dropped here"; expanded by default = !doneCollapsed
					JtKb.add(tr, JtKb.el("td"));
					var dcb = expandedBox(JtKb.add(tr, JtKb.el("td", "JtKb-setCenter")), [], JtKb.DONE_ID, col.name);
					dcb.checked = !work.doneCollapsed;
					dcb.onchange = function() {
						work.doneCollapsed = !dcb.checked;
					};
					return;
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
				td = JtKb.add(tr, JtKb.el("td", "JtKb-setCenter"));
				expandedBox(td, work.collapsedDefault, col.id, col.name || "");
			})(order[r], r);
		}
	};
	renderRows();

	// Tags view columns: order, shown, expanded by default
	var tagOrder = me._tagColumns(true);
	if (tagOrder.length) {
		JtKb.add(dlg, JtKb.el("h3", "JtKb-setSub", this._m("setTagsTitle")));
		var ttable = JtKb.add(dlg, JtKb.el("table", "JtKb-setTable JtKb-setTagTable"));
		var thr = JtKb.add(JtKb.add(ttable, JtKb.el("thead")), JtKb.el("tr"));
		JtKb.add(thr, JtKb.el("th", null, this._m("setOrder")));
		JtKb.add(thr, JtKb.el("th", null, this._m("setShow")));
		JtKb.add(thr, JtKb.el("th", null, this._m("setTag")));
		JtKb.add(thr, JtKb.el("th", null, this._m("setExpanded")));
		var ttbody = JtKb.add(ttable, JtKb.el("tbody"));
		var renderTagRows = function() {
			JtKb.clear(ttbody);
			var all2 = tagOrder.concat([{ id: JtKb.NO_TAG, name: me._m("tagNone"), color: null, fixed: true }]);
			for (var r = 0; r < all2.length; r++) {
				(function(tag, idx) {
					var tr = JtKb.add(ttbody, JtKb.el("tr"));
					tr.setAttribute("data-tag", String(tag.id));
					var td = JtKb.add(tr, JtKb.el("td", "JtKb-setMove"));
					if (!tag.fixed) {
						var up = me._button(td, null, "JtKb-iconBtn JtKb-up", "JtKb-i-up", function() {
							tagOrder.splice(idx, 1);
							tagOrder.splice(idx - 1, 0, tag);
							renderTagRows();
						});
						up.title = me._m("moveUp");
						up.setAttribute("aria-label", me._m("moveUp") + ": " + tag.name);
						up.disabled = idx === 0;
						var dn = me._button(td, null, "JtKb-iconBtn JtKb-down", "JtKb-i-down", function() {
							tagOrder.splice(idx, 1);
							tagOrder.splice(idx + 1, 0, tag);
							renderTagRows();
						});
						dn.title = me._m("moveDown");
						dn.setAttribute("aria-label", me._m("moveDown") + ": " + tag.name);
						dn.disabled = idx === tagOrder.length - 1;
					}
					td = JtKb.add(tr, JtKb.el("td"));
					if (!tag.fixed) {
						var show = JtKb.add(td, document.createElement("input"));
						show.type = "checkbox";
						show.className = "JtKb-setTagShow";
						show.checked = JtKb.indexOf(work.tagHidden, String(tag.id)) < 0;
						show.setAttribute("aria-label", me._m("setShow") + ": " + tag.name);
						show.onchange = function() {
							var at = JtKb.indexOf(work.tagHidden, String(tag.id));
							if (show.checked && at >= 0) {
								work.tagHidden.splice(at, 1);
							} else if (!show.checked && at < 0) {
								work.tagHidden.push(String(tag.id));
							}
						};
					}
					td = JtKb.add(tr, JtKb.el("td", "JtKb-setName"));
					if (!tag.fixed) {
						JtKb.add(td, me._tagChip(tag));
					} else {
						JtKb.add(td, JtKb.el("span", null, tag.name));
					}
					expandedBox(JtKb.add(tr, JtKb.el("td", "JtKb-setCenter")), work.tagCollapsedDefault, tag.id, tag.name);
				})(all2[r], r);
			}
		};
		renderTagRows();
	}

	var cardBoxes = this._cardSwitches(dlg, work);
	var pd = JtKb.add(dlg, JtKb.el("label", "JtKb-setDays"));
	JtKb.add(pd, JtKb.el("span", null, this._m("progressDisplay")));
	var psel = JtKb.add(pd, document.createElement("select"));
	psel.className = "JtKb-setProgress";
	for (i = 0; i < JtKb.PROGRESS_STYLES.length; i++) {
		var po = JtKb.add(psel, JtKb.el("option", null, this._m("progress_" + JtKb.PROGRESS_STYLES[i])));
		po.value = JtKb.PROGRESS_STYLES[i];
	}
	psel.value = work.progressStyle || "barNumber";
	var cw = JtKb.add(dlg, JtKb.el("label", "JtKb-setDays JtKb-setColW"));
	JtKb.add(cw, JtKb.el("span", null, this._m("colWidth")));
	var cwMode = JtKb.add(cw, document.createElement("select"));
	cwMode.className = "JtKb-setColWMode";
	var cwModes = ["fixed", "fit"];
	for (i = 0; i < cwModes.length; i++) {
		var co = JtKb.add(cwMode, JtKb.el("option", null, this._m("colWidth_" + cwModes[i])));
		co.value = cwModes[i];
	}
	cwMode.value = work.colWidthMode === "fit" ? "fit" : "fixed";
	var cwPx = JtKb.add(cw, document.createElement("input"));
	cwPx.type = "number";
	cwPx.min = String(JtKb.COL_W_MIN);
	cwPx.max = String(JtKb.COL_W_MAX);
	cwPx.step = "10";
	cwPx.className = "JtKb-setColWPx";
	cwPx.value = String(work.colWidth || JtKb.COL_W_DEFAULT);
	cwPx.setAttribute("aria-label", this._m("colWidth") + " (" + this._m("colWidthPx") + ")");
	var cwHint = JtKb.add(cw, JtKb.el("span", "JtKb-hint"));
	var cwSync = function() {
		var fit = cwMode.value === "fit";
		cwPx.disabled = fit;
		cwPx.style.display = fit ? "none" : "";
		JtKb.setText(cwHint, me._m(fit ? "colWidthFitHint" : "colWidthPx"));
	};
	cwMode.onchange = cwSync;
	cwSync();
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
		work.collapsedDefault = [];
		work.doneCollapsed = false;
		work.doneHidden = false;
		days.value = "14";
		psel.value = "barNumber";
		for (var k in cardBoxes) {
			if (cardBoxes.hasOwnProperty(k)) {
				cardBoxes[k].checked = true;
			}
		}
		cwMode.value = "fixed";
		cwPx.value = String(JtKb.COL_W_DEFAULT);
		cwSync();
		order = JtKanban.orderColumns(all, { order: [], hidden: [] });
		order.push(doneRow);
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
		var w = parseInt(cwPx.value, 10);
		if (cwMode.value !== "fit" && !(w >= JtKb.COL_W_MIN && w <= JtKb.COL_W_MAX)) {
			JtKb.setText(err, me._m("colWidthErr"));
			cwPx.focus();
			return;
		}
		work.doneDays = n;
		work.progressStyle = psel.value;
		work.cardTags = cardBoxes.cardTags.checked;
		work.cardLocation = cardBoxes.cardLocation.checked;
		work.cardProgress = cardBoxes.cardProgress.checked;
		work.colWidthMode = cwMode.value === "fit" ? "fit" : "fixed";
		if (w >= JtKb.COL_W_MIN && w <= JtKb.COL_W_MAX) {
			work.colWidth = w;
		}
		work.tagOrder = [];
		for (var t = 0; t < tagOrder.length; t++) {
			work.tagOrder.push(String(tagOrder[t].id));
		}
		me._collapsedNow = {};   // the new "expanded by default" settings apply now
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
	// keyboard focus on Save, but the dialog opens at its top (a plain focus() scrolls the dialog to the button)
	try {
		save.focus({ preventScroll: true });
	} catch (e) {
		save.focus();
	}
	dlg.scrollTop = 0;
	overlay.scrollTop = 0;
};

/*
 * "Cards show": tags, location, progress. Only what a card shows (board, Tags view): the task, search and filters, the
 * details (hover card, side panel), the Gantt chart and the export stay complete. "Progress" off hides the percent and
 * the newest progress entry, whatever "Progress display" says; that setting still applies to the Gantt bars.
 */
JtKb.CARD_PARTS = [["cardTags", "tags"], ["cardLocation", "location"], ["cardProgress", "setCardProgress"]];

JtKb.prototype._cardSwitches = function(dlg, work) {
	var row = JtKb.add(dlg, JtKb.el("div", "JtKb-setDays JtKb-setCard")), boxes = {}, hint;
	row.setAttribute("role", "group");
	row.setAttribute("aria-label", this._m("setCardShow"));
	JtKb.add(row, JtKb.el("span", null, this._m("setCardShow")));
	for (var i = 0; i < JtKb.CARD_PARTS.length; i++) {
		var l = JtKb.add(row, JtKb.el("label", "JtKb-setCardPart"));
		var cb = boxes[JtKb.CARD_PARTS[i][0]] = JtKb.add(l, document.createElement("input"));
		cb.type = "checkbox";
		cb.checked = work[JtKb.CARD_PARTS[i][0]] !== false;
		cb.setAttribute("data-part", JtKb.CARD_PARTS[i][0]);
		JtKb.add(l, JtKb.el("span", null, this._m(JtKb.CARD_PARTS[i][1])));
	}
	hint = JtKb.add(row, JtKb.el("span", "JtKb-hint", this._m("setCardHint")));
	hint.id = this._root.id + "_cardHint";
	row.setAttribute("aria-describedby", hint.id);
	return boxes;
};

JtKb.prototype._closeSettings = function() {
	if (this._settingsEl && this._settingsEl.parentNode) {
		this._settingsEl.parentNode.removeChild(this._settingsEl);
	}
	this._settingsEl = null;
};
