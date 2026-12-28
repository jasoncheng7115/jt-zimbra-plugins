/*
 * jt-zbr-2fa - Classic UI zimlet: puts the page with the user's two-factor settings into Preferences.
 *
 * The page itself comes from the server (extension jt-zbr-2fa) and is shown in a frame; this zimlet only adds the entry
 * and switches off Zimbra's own section in Preferences > Accounts. Users without two-factor login see nothing.
 * ES3, ASCII only; methods on the prototype (Zimbra's zimlet compressor).
 * Source: https://github.com/jasoncheng7115/jt-zimbra-plugins (AGPL-3.0).
 */

function jt_zbr_2fa_HandlerObject() {
}
jt_zbr_2fa_HandlerObject.prototype = new ZmZimletBase();
jt_zbr_2fa_HandlerObject.prototype.constructor = jt_zbr_2fa_HandlerObject;

var JtZbr2fa = jt_zbr_2fa_HandlerObject;

JtZbr2fa.VERSION = "@VERSION@";   // set by build_zimlets.py from ../VERSION
JtZbr2fa.SECTION = "JT_ZBR_2FA";
JtZbr2fa.PAGE = "/service/extension/jt-zbr-2fa/account?theme=light";   // the Classic UI has no dark theme

JtZbr2fa.prototype.init = function() {
	if (appCtxt.isChildWindow || !window.ZmPref || !ZmPref.registerPrefSection
			|| !(appCtxt.get(ZmSetting.TWO_FACTOR_AUTH_AVAILABLE) || appCtxt.get(ZmSetting.TWO_FACTOR_AUTH_ENABLED))) {
		return;
	}
	ZmPref.registerPrefSection(JtZbr2fa.SECTION, {title: this._text("title"), icon: "Padlock", priority: 25,
		manageChanges: true, prefs: [], createView: JtZbr2fa.view});
	// only in this window, nothing is saved: one place for these settings is enough
	appCtxt.set(ZmSetting.TWO_FACTOR_AUTH_AVAILABLE, false, null, null, true);
};

/* called by Preferences when it opens: its classes are loaded only then */
JtZbr2fa.view = function(parent, section, controller) {
	var page = new ZmPreferencesPage(parent, section, controller);
	page.showMe = JtZbr2fa.showMe;
	page.hasResetButton = JtZbr2fa.no;
	return page;
};

JtZbr2fa.no = function() {
	return false;
};

/* takes the place of ZmPreferencesPage.prototype.showMe; "this" is the page. The frame is made again each time, so that
   it shows what is true now */
JtZbr2fa.showMe = function() {
	var el = this.getHtmlElement();
	var frame = document.createElement("iframe");
	DwtTabViewPage.prototype.showMe.call(this);
	Dwt.setTitle(this._title);
	this._controller._resetOperations(this._controller._toolbar, this._section.id);
	while (el.firstChild) {
		el.removeChild(el.firstChild);
	}
	el.style.overflow = "hidden";
	frame.id = "JtZbr2faFrame";
	frame.title = this._section.title;
	frame.src = JtZbr2fa.PAGE;
	frame.style.cssText = "display:block;width:100%;height:100%;border:0";
	el.appendChild(frame);
	this.hasRendered = true;
};

JtZbr2fa.prototype._text = function(key) {
	var s = "";
	try {
		s = this.getMessage(key);
	} catch (e) {
		s = "";
	}
	return typeof s === "string" && s && s.indexOf("???") !== 0 ? s : key;
};
