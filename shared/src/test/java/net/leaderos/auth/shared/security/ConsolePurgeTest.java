package net.leaderos.auth.shared.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ConsolePurgeTest {

    @Test
    void targetsParseOnlyKnownNames() {
        assertEquals(ConsolePurge.Target.ALTGUARD, ConsolePurge.Target.parse("AltGuard"));
        assertEquals(ConsolePurge.Target.XBOX, ConsolePurge.Target.parse("xbox"));
        assertEquals(ConsolePurge.Target.ALL, ConsolePurge.Target.parse("ALL"));
        assertNull(ConsolePurge.Target.parse(null));
        assertNull(ConsolePurge.Target.parse("bans"));
        assertTrue(ConsolePurge.Target.ALL.includesAltGuard() && ConsolePurge.Target.ALL.includesXbox());
        assertFalse(ConsolePurge.Target.XBOX.includesAltGuard());
        assertFalse(ConsolePurge.Target.ALTGUARD.includesXbox());
    }

    @Test
    void confirmWithoutRequestOnlyAsks() {
        ConsolePurge purge = new ConsolePurge();
        assertEquals(ConsolePurge.Step.CONFIRMATION_NEEDED, purge.request(ConsolePurge.Target.ALL, true, 0));
        assertEquals(ConsolePurge.Step.RUN, purge.request(ConsolePurge.Target.ALL, true, 1));
    }

    @Test
    void confirmationMustMatchTheTargetAndBeInTime() {
        ConsolePurge purge = new ConsolePurge();
        assertEquals(ConsolePurge.Step.CONFIRMATION_NEEDED, purge.request(ConsolePurge.Target.XBOX, false, 0));
        // Another target replaces the request and needs its own confirmation.
        assertEquals(ConsolePurge.Step.CONFIRMATION_NEEDED, purge.request(ConsolePurge.Target.ALL, true, 10));
        assertEquals(ConsolePurge.Step.CONFIRMATION_NEEDED, purge.request(ConsolePurge.Target.XBOX, true, 20));
        // Too late.
        assertEquals(ConsolePurge.Step.CONFIRMATION_NEEDED,
                purge.request(ConsolePurge.Target.XBOX, true, 21 + ConsolePurge.CONFIRM_MILLIS));
        long requested = 21 + ConsolePurge.CONFIRM_MILLIS;
        assertEquals(ConsolePurge.Step.RUN, purge.request(ConsolePurge.Target.XBOX, true, requested + 5));
    }

    @Test
    void confirmationIsUsedOnceAndPurgesDoNotOverlap() {
        ConsolePurge purge = new ConsolePurge();
        purge.request(ConsolePurge.Target.ALTGUARD, false, 0);
        assertEquals(ConsolePurge.Step.RUN, purge.request(ConsolePurge.Target.ALTGUARD, true, 1));
        assertEquals(ConsolePurge.Step.BUSY, purge.request(ConsolePurge.Target.ALTGUARD, true, 2));
        assertEquals(ConsolePurge.Step.BUSY, purge.request(ConsolePurge.Target.XBOX, false, 2));
        purge.finish();
        assertEquals(ConsolePurge.Step.CONFIRMATION_NEEDED, purge.request(ConsolePurge.Target.ALTGUARD, true, 3));
    }

    @Test
    void aClockThatMovedBackDoesNotConfirm() {
        ConsolePurge purge = new ConsolePurge();
        purge.request(ConsolePurge.Target.ALL, false, 100_000);
        assertEquals(ConsolePurge.Step.CONFIRMATION_NEEDED, purge.request(ConsolePurge.Target.ALL, true, 50_000));
    }
}
