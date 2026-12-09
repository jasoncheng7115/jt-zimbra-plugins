package io.github.jasoncheng7115.zbrdoc;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Map;

/**
 * One-time open tickets: 32 random bytes (base64url), in the memory of this mailbox server only, valid 60 seconds,
 * usable once, bound to the account that asked for it. The zimlet posts the ticket to the host page, which turns it
 * into an access token; the token itself never passes through the browser's JavaScript.
 */
final class Tickets {

    static final long TTL_MS = 60_000L;
    private static final int MAX = 20_000;
    /** unused, unexpired tickets one account may hold: one user cannot fill the table for everyone */
    static final int PER_ACCOUNT = 30;
    private static final SecureRandom RNG = new SecureRandom();
    private static final Map<String, Ticket> MAP = new HashMap<>();

    private Tickets() {
    }

    static final class Ticket {
        final String accountId, fileId, mode, serverId, name, ext;
        final long created;

        Ticket(String accountId, String fileId, String mode, String serverId, String name, String ext, long created) {
            this.accountId = accountId;
            this.fileId = fileId;
            this.mode = mode;
            this.serverId = serverId;
            this.name = name;
            this.ext = ext;
            this.created = created;
        }
    }

    /** A new ticket, or null when the account already holds too many unused tickets or the table is full. */
    static synchronized String create(String accountId, String fileId, String mode, String serverId, String name, String ext,
        long now) {
        MAP.values().removeIf(t -> now - t.created > TTL_MS || now < t.created);
        if (MAP.size() >= MAX) {
            return null;
        }
        int mine = 0;
        for (Ticket t : MAP.values()) {
            if (t.accountId.equalsIgnoreCase(accountId) && ++mine >= PER_ACCOUNT) {
                return null;
            }
        }
        byte[] b = new byte[32];
        RNG.nextBytes(b);
        String id = Tokens.b64(b);
        MAP.put(id, new Ticket(accountId, fileId, mode, serverId, name, ext, now));
        return id;
    }

    /**
     * Removes the ticket (whatever happens next: it can never be used twice) and returns it when it is unexpired and
     * belongs to the account; otherwise null.
     */
    static synchronized Ticket take(String id, String accountId, long now) {
        if (id == null || id.length() != 43) {
            return null;
        }
        Ticket t = MAP.remove(id);
        if (t == null || now - t.created > TTL_MS || now < t.created || !t.accountId.equalsIgnoreCase(accountId)) {
            return null;
        }
        return t;
    }
}
