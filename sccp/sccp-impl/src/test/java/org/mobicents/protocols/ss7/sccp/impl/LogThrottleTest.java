package org.mobicents.protocols.ss7.sccp.impl;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Repeated MTP-STATUS and SSC lines (Q.704 11.2.3.1, Q.714 5.2.7.1) are logged once per interval and key.
 */
public class LogThrottleTest {

    @Test
    public void testOncePerIntervalPerKey() {
        LogThrottle hour = new LogThrottle(3600000);
        assertTrue(hour.allow(100));
        assertFalse(hour.allow(100));
        assertTrue(hour.allow(200)); // another key has its own interval

        LogThrottle none = new LogThrottle(0);
        assertTrue(none.allow(100));
        assertTrue(none.allow(100));
    }
}
