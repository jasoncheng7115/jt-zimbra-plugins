package io.github.jasoncheng7115.zbrsso;

import java.security.GeneralSecurityException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import com.zimbra.common.account.ZAttrProvisioning;
import com.zimbra.common.service.ServiceException;
import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;
import com.zimbra.cs.account.Server;

import io.github.jasoncheng7115.zbrsso.Provider.Refused;

/** What is wrong on this mailbox server: a short code, with the domain after a colon where there is one. Empty: all is well. */
final class Health {

    /** Set by the extension while it loads. */
    static volatile boolean settingsProblem;
    private static volatile boolean webDoor;
    private static volatile boolean adminDoor;
    private static final int MAX_ASKED = 20;
    /** The provider changes its certificate before it runs out: ours has to be there then. */
    private static final int CERTIFICATE_DAYS = 14;
    private static final int MAX_WAIT_SECONDS = 14;

    private Health() {
    }

    private static volatile boolean syncProblem;
    private static volatile boolean recoveryProblem;

    static void settingsBroken() {
        settingsProblem = true;
    }

    static void recoveryOpen() {
        recoveryProblem = true;
    }

    static void syncBroken() {
        syncProblem = true;
    }

    static void door(boolean adminServlet) {
        if (adminServlet) {
            adminDoor = true;
        } else {
            webDoor = true;
        }
    }

    static List<String> problems() {
        List<String> out = new ArrayList<>();
        if (settingsProblem) {
            out.add("settings");
        }
        if (syncProblem) {
            out.add("sync_name");
        }
        if (!webDoor || !adminDoor || recoveryProblem) {
            out.add("login_request");   // SMTP logins and recovery codes are not told apart
        }
        try {
            Provisioning prov = Provisioning.getInstance();
            boolean any = false;
            List<DomainSettings> ask = new ArrayList<>();
            for (Domain d : prov.getAllDomains()) {
                boolean ours = JtZbrSsoExtension.MECH.equals(d.getAuthMech());
                DomainSettings s = Settings.of(d.getName());
                boolean required = s != null && s.mode == DomainSettings.Mode.required;
                any |= ours;
                if (ours != required) {
                    out.add((ours ? "no_settings:" : "not_active:") + d.getName());
                }
                if (ours && d.getBooleanAttr(ZAttrProvisioning.A_zimbraAuthFallbackToLocal, false)) {
                    out.add("fallback:" + d.getName());   // the old local password would open the mailbox
                }
                if (s == null || s.mode == DomainSettings.Mode.off) {
                    continue;
                }
                if (required && !s.address("login?d=" + s.domain).equals(d.getAttr(ZAttrProvisioning.A_zimbraWebClientLoginURL))) {
                    out.add("login_address:" + d.getName());
                }
                if (required && !d.getMultiAttrSet(ZAttrProvisioning.A_zimbraVirtualHostname).contains(s.host())) {
                    out.add("virtual_host:" + d.getName());   // Zimbra's login page finds the domain by this name
                }
                if (s.saml && !Referers.usable(prov, d, s)) {
                    out.add("saml_virtual_host:" + d.getName());
                } else if (s.saml && !Referers.allowed(prov, d, s)) {
                    out.add("saml_host:" + d.getName());   // Zimbra would refuse the provider's answers
                }
                if (!s.isTested()) {
                    out.add("not_tested:" + d.getName());
                }
                if (required && s.saml && !s.samlSigned) {
                    out.add("saml_unsigned:" + d.getName());   // no application codes
                }
                if (required && s.oldPasswordUntil > System.currentTimeMillis()) {
                    out.add("old_password:" + d.getName());
                }
                if (ask.size() < MAX_ASKED) {
                    ask.add(s);
                }
            }
            providers(out, ask);
            Server local = prov.getLocalServer();
            for (String url : local.getMtaAuthURL()) {
                if (any && !url.contains(":" + local.getMtaAuthPort() + "/")) {
                    out.add("mta_port");   // SMTP logins with application codes would fail
                    break;
                }
            }
            if (any && !prov.getConfig().isAuthTokenValidityValueEnabled()) {
                out.add("sessions");   // blocking an account would leave its open sessions
            }
            for (Server x : prov.getAllServers()) {
                if (any && (x.getMultiAttrSet(ZAttrProvisioning.A_zimbraServiceEnabled).contains("imapd")
                        || !x.getMultiAttrSet(ZAttrProvisioning.A_zimbraReverseProxyUpstreamImapServers).isEmpty())) {
                    out.add("imapd");   // a process of its own that loads no extensions: IMAP logins are refused there
                    break;
                }
            }
        } catch (ServiceException e) {
            out.add("ldap");
        }
        return out;
    }

    /** All at the same time: several that do not answer must not add up. */
    private static void providers(List<String> out, List<DomainSettings> list) {
        if (list.isEmpty()) {
            return;
        }
        ExecutorService pool = Executors.newFixedThreadPool(list.size());
        try {
            List<Callable<String>> work = new ArrayList<>();
            for (DomainSettings s : list) {
                work.add(() -> provider(s));
            }
            List<Future<String>> done = pool.invokeAll(work, MAX_WAIT_SECONDS, TimeUnit.SECONDS);
            for (int i = 0; i < done.size(); i++) {
                String code;
                try {
                    code = done.get(i).isCancelled() ? "provider_down" : done.get(i).get();
                } catch (ExecutionException e) {
                    ZimbraLog.extensions.warn("%s: check of the provider failed", JtZbrSsoExtension.PRODUCT, e);
                    code = "provider_down";
                }
                if (code != null) {
                    out.add(code + ":" + list.get(i).domain);
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            pool.shutdownNow();
        }
    }

    private static String provider(DomainSettings s) {
        try {
            if (s.saml) {
                Instant soon = Instant.now().plus(CERTIFICATE_DAYS, ChronoUnit.DAYS);
                return Saml.certificates(s.samlCerts).stream().allMatch(c -> c.getNotAfter().toInstant().isBefore(soon)) ? "saml_cert" : null;
            }
            Provider p = Provider.of(s);
            p.check();
            return Math.abs(p.clockDifference()) > Provider.CLOCK_SECONDS ? "clock" : null;
        } catch (Refused e) {
            return e.code;
        } catch (GeneralSecurityException e) {
            return "saml_cert";
        }
    }
}
