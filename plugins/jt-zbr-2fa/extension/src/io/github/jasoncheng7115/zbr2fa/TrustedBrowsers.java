package io.github.jasoncheng7115.zbr2fa;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import javax.servlet.http.Cookie;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.soap.AccountConstants;
import com.zimbra.common.soap.Element;
import com.zimbra.common.util.ZimbraCookie;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.AccountServiceException;
import com.zimbra.cs.account.TrustedDevice;
import com.zimbra.cs.account.TrustedDeviceToken;
import com.zimbra.cs.account.auth.twofactor.TrustedDevices;
import com.zimbra.soap.SoapServlet;

/**
 * "Always trust this computer": the browser keeps a random token (cookie ZM_TRUST_TOKEN) and is not asked for a code
 * until it runs out. The password is still needed. LDAP has only the hash: t2:id:hash:created:expires:browser (t1, of
 * version 0.1.0, without the browser)
 */
final class TrustedBrowsers implements TrustedDevices {

    static final int MAX = 20;
    private static final int LENGTH = 40;
    private static final String ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789";

    private final Account account;

    TrustedBrowsers(Account a) {
        account = a;
    }

    private static final class Token implements TrustedDeviceToken {
        final int id;
        final String text;
        long expires;

        Token(int id, String text, long expires) {
            this.id = id;
            this.text = text;
            this.expires = expires;
        }

        @Override
        public Integer getId() {
            return id;
        }

        @Override
        public Long getExpires() {
            return expires;
        }

        @Override
        public void setExpires(long t) {
            expires = t;
        }

        @Override
        public void setDelete() {
            expires = 0;
        }

        @Override
        public boolean isExpired() {
            return expires <= System.currentTimeMillis();
        }

        /** The login page reads the two elements and writes the cookie itself; other clients get the cookie here. */
        @Override
        public void encode(HttpServletResponse resp, Element el, boolean secure) {
            long left = Math.max(0, expires - System.currentTimeMillis());
            el.addAttribute(AccountConstants.E_TRUSTED_TOKEN, text, Element.Disposition.CONTENT);
            el.addAttribute(AccountConstants.E_TRUST_LIFETIME, left, Element.Disposition.CONTENT);
            if (resp != null) {
                ZimbraCookie.addHttpOnlyCookie(resp, ZimbraCookie.COOKIE_ZM_TRUST_TOKEN, text, ZimbraCookie.PATH_ROOT,
                        (int) Math.min(Integer.MAX_VALUE, left / 1000), secure);
            }
        }
    }

    private final class Entry implements TrustedDevice {
        final int id;
        final String hash;
        final long created;
        final long expires;
        final String browser;
        final String line;

        Entry(int id, String hash, long created, long expires, String browser) {
            this.id = id;
            this.hash = hash;
            this.created = created;
            this.expires = expires;
            this.browser = browser == null ? Browser.UNKNOWN : browser;
            line = (browser == null ? "t1:" : "t2:") + id + ":" + hash + ":" + created + ":" + expires + (browser == null ? "" : ":" + browser);
        }

        @Override
        public void register() throws ServiceException {
            change("+", line);
        }

        @Override
        public void revoke() throws ServiceException {
            change("-", line);
        }

        @Override
        public boolean verify(Map<String, Object> attrs) {
            return !isExpired();
        }

        @Override
        public Map<String, Object> getAttrs() {
            return new HashMap<>();
        }

        @Override
        public TrustedDeviceToken getToken() {
            return null;   // cannot be read back
        }

        @Override
        public Integer getTokenId() {
            return id;
        }

        @Override
        public long getExpires() {
            return expires;
        }

        /** Also ends when the password was changed after the browser was trusted. */
        @Override
        public boolean isExpired() {
            Date pw = account.getPasswordModifiedTime();
            return expires <= System.currentTimeMillis() || (pw != null && pw.getTime() > created);
        }
    }

    private List<Entry> all() {
        List<Entry> out = new ArrayList<>();
        for (String line : account.getTwoFactorAuthTrustedDevices()) {
            String[] p = line.split(":", -1);
            try {
                if (p.length == 5 && "t1".equals(p[0]) || p.length == 6 && "t2".equals(p[0])) {
                    out.add(new Entry(Integer.parseInt(p[1]), p[2], Long.parseLong(p[3]), Long.parseLong(p[4]), p.length == 6 ? p[5] : null));
                }
            } catch (NumberFormatException e) {
                continue;   // not ours
            }
        }
        return out;
    }

    private void change(String op, String line) throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        m.put(op + ZAttrProvisioning.A_zimbraTwoFactorAuthTrustedDevices, line);
        Store.put(account, m);
    }

    private Entry find(TrustedDeviceToken t) {
        if (t instanceof Token) {
            for (Entry e : all()) {
                if (e.id == ((Token) t).id && Store.matches(e.hash, ((Token) t).text)) {
                    return e;
                }
            }
        }
        return null;
    }

    /** @return null when trusting is not allowed: the login goes on, the browser is asked again next time. */
    @Override
    public TrustedDeviceToken registerTrustedDevice(Map<String, Object> attrs) throws ServiceException {
        if (!account.isFeatureTrustedDevicesEnabled() || LoginDoor.programPort() != 0
                || !new SecondStep(account, account.getName()).isSetUp()) {
            return null;
        }
        long now = System.currentTimeMillis();
        long life = account.getTwoFactorAuthTrustedDeviceTokenLifetime();
        if (life <= 0) {
            return null;
        }
        synchronized (TrustedBrowsers.class) {
            Store.refresh(account);
            Entry oldest = null;
            int count = 0;
            for (Entry e : all()) {
                if (e.isExpired()) {
                    e.revoke();
                    continue;
                }
                count++;
                oldest = oldest == null || e.created < oldest.created ? e : oldest;
            }
            if (count >= MAX && oldest != null) {
                oldest.revoke();
            }
            int id = 1 + Store.RNG.nextInt(Integer.MAX_VALUE - 1);
            String text = id + "." + Store.random(ALPHABET, LENGTH);
            new Entry(id, Store.hash(text), now, now + life, LoginDoor.browser()).register();
            ZimbraLogs.event("browser trusted", account);
            return new Token(id, text, now + life);
        }
    }

    @Override
    public List<TrustedDevice> getTrustedDevices() {
        List<TrustedDevice> out = new ArrayList<>();
        for (Entry e : all()) {
            if (!e.isExpired()) {
                out.add(e);
            }
        }
        return out;
    }

    /** For the page: id, expires (ms), browser (see {@link Browser}), and whether it is the one that asks. */
    JSONArray list(TrustedDeviceToken mine) throws JSONException {
        Entry here = find(mine);
        JSONArray out = new JSONArray();
        for (Entry e : all()) {
            if (!e.isExpired()) {
                out.put(new JSONObject().put("id", e.id).put("expires", e.expires).put("browser", e.browser)
                        .put("here", here != null && here.id == e.id));
            }
        }
        return out;
    }

    void revoke(int id) throws ServiceException {
        synchronized (TrustedBrowsers.class) {
            Store.refresh(account);
            for (Entry e : all()) {
                if (e.id == id) {
                    e.revoke();
                }
            }
        }
    }

    @Override
    public void revokeTrustedDevice(TrustedDeviceToken t) throws ServiceException {
        Entry e = find(t);
        if (e != null) {
            e.revoke();
        }
    }

    @Override
    public void revokeAllTrustedDevices() throws ServiceException {
        Map<String, Object> m = new HashMap<>();
        m.put(ZAttrProvisioning.A_zimbraTwoFactorAuthTrustedDevices, "");
        Store.put(account, m);
    }

    @Override
    public void revokeOtherTrustedDevices(TrustedDeviceToken keep) throws ServiceException {
        synchronized (TrustedBrowsers.class) {
            Store.refresh(account);
            Entry k = find(keep);
            for (Entry e : all()) {
                if (k == null || e.id != k.id) {
                    e.revoke();
                }
            }
        }
    }

    @Override
    public void verifyTrustedDevice(TrustedDeviceToken t, Map<String, Object> attrs) throws ServiceException {
        Entry e = find(t);
        if (e == null || e.isExpired() || !account.isFeatureTrustedDevicesEnabled()) {
            throw AccountServiceException.INVALID_TRUSTED_DEVICE_TOKEN();
        }
    }

    /** @return the token the client sent, or null when this account does not know it (then a code is asked for). */
    @Override
    public TrustedDeviceToken getTokenFromRequest(Element req, Map<String, Object> context) {
        Element e = req.getOptionalElement(AccountConstants.E_TRUSTED_TOKEN);
        String text = e == null ? req.getAttribute(AccountConstants.E_TRUSTED_TOKEN, null) : e.getText();
        return known(text, (HttpServletRequest) context.get(SoapServlet.SERVLET_REQUEST));
    }

    /** @param given what the request says itself; without it the cookie counts */
    TrustedDeviceToken known(String given, HttpServletRequest http) {
        String text = given;
        if (text == null || text.isEmpty()) {
            Cookie[] cookies = http == null ? null : http.getCookies();
            for (Cookie c : cookies == null ? new Cookie[0] : cookies) {
                if (ZimbraCookie.COOKIE_ZM_TRUST_TOKEN.equals(c.getName())) {
                    text = c.getValue();
                }
            }
        }
        int dot = text == null ? -1 : text.indexOf('.');
        if (dot < 1 || text.length() > 100) {
            return null;
        }
        try {
            Token t = new Token(Integer.parseInt(text.substring(0, dot)), text, 0);
            Entry known = find(t);
            if (known == null) {
                return null;
            }
            t.expires = known.isExpired() ? 0 : known.expires;
            return t;
        } catch (NumberFormatException x) {
            return null;
        }
    }

    @Override
    public TrustedDevice getTrustedDeviceByTrustedToken(TrustedDeviceToken t) {
        return find(t);
    }
}
