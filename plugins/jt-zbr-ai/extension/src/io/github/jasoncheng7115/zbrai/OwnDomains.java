package io.github.jasoncheng7115.zbrai;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import com.zimbra.common.util.ZimbraLog;
import com.zimbra.cs.account.Account;
import com.zimbra.cs.account.Domain;
import com.zimbra.cs.account.Provisioning;

/** Registrable domains of this Zimbra (for lookalike checks): the user's own first, then every local domain. */
final class OwnDomains {

    private static final long TTL_MS = 10 * 60_000;
    private static final int MAX = 300;
    private static volatile List<String> all = List.of();
    private static volatile long loaded;

    private OwnDomains() {
    }

    static List<String> sites(Account acct) {
        Set<String> s = new LinkedHashSet<>();
        String own = Rules.site(acct.getDomainName());
        if (!own.isEmpty()) {
            s.add(own);
        }
        s.addAll(allSites());
        return new ArrayList<>(s);
    }

    private static List<String> allSites() {
        long now = System.currentTimeMillis();
        if (now - loaded > TTL_MS) {
            synchronized (OwnDomains.class) {
                if (now - loaded > TTL_MS) {
                    Set<String> s = new LinkedHashSet<>();
                    try {
                        for (Domain d : Provisioning.getInstance().getAllDomains()) {
                            if (s.size() >= MAX) {
                                break;
                            }
                            String site = Rules.site(d.getName());
                            if (!site.isEmpty()) {
                                s.add(site);
                            }
                        }
                    } catch (Exception e) {
                        ZimbraLog.extensions.warn("%s: cannot list domains: %s", JtZbrAiExtension.NAME, e.toString());
                    }
                    all = List.copyOf(s);
                    loaded = now;
                }
            }
        }
        return all;
    }
}
