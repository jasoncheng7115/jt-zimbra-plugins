package io.github.jasoncheng7115.zbr2fa;

import java.util.Map;

/**
 * Limits guesses of the second step, and refuses a code that was already used. Zimbra's own lockout is off by default,
 * and six digits need a limit. In memory, per mailbox server; the last used code is also kept in LDAP (SecondStep).
 */
final class Guard {

    static final int MAX = 20_000;
    static final int MAX_FAILURES = 5;
    static final long PAUSE_MS = 5 * 60_000L;
    static final long MAX_PAUSE_MS = 60 * 60_000L;

    private static final class State {
        int failures;
        int pauses;
        long pausedUntil;
        long lastStep = -1;
    }

    private static final Map<String, State> STATES = new Bounded<>(MAX);

    private Guard() {
    }

    /**
     * Before a code is checked: counts it as wrong already, so that many at the same time do not get more tries.
     * {@link #passed} takes it back.
     *
     * @return -1: paused, do not check; else the length of the pause that starts now if the code is wrong, or 0.
     *         It doubles each time, until a right code comes.
     */
    static synchronized long attempt(String id, long now) {
        State s = STATES.computeIfAbsent(id, k -> new State());
        if (s.pausedUntil > now) {
            return -1;
        }
        if (++s.failures < MAX_FAILURES) {
            return 0;
        }
        s.failures = 0;
        long pause = Math.min(MAX_PAUSE_MS, PAUSE_MS << Math.min(s.pauses, 10));
        s.pauses++;
        s.pausedUntil = now + pause;
        return pause;
    }

    static synchronized void passed(String id) {
        State s = STATES.get(id);
        if (s != null) {
            s.failures = 0;
            s.pauses = 0;
            s.pausedUntil = 0;
        }
    }

    /** @return false when this or a later step was already used (a code is good for one login only). */
    static synchronized boolean useStep(String id, long step, long lastStored) {
        State s = STATES.computeIfAbsent(id, k -> new State());
        if (step <= Math.max(s.lastStep, lastStored)) {
            return false;
        }
        s.lastStep = step;
        return true;
    }

    static synchronized void forgetStep(String id) {
        State s = STATES.get(id);
        if (s != null) {
            s.lastStep = -1;
        }
    }

    static synchronized void forget(String id) {
        STATES.remove(id);
    }
}
