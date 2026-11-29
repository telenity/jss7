package org.mobicents.protocols.ss7.sccp.impl;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Lets a repeated log line through at most once per interval and key (e.g. per DPC):
 * {@code if (throttle.allow(dpc)) logger.warn(...)}.
 */
final class LogThrottle {
    private final long intervalMs;
    private final Map<Object, Long> next = new ConcurrentHashMap<>();

    LogThrottle(long intervalMs) {
        this.intervalMs = intervalMs;
    }

    boolean allow(Object key) {
        long now = System.currentTimeMillis();
        Long n = next.get(key);
        if (n != null && now < n)
            return false;
        next.put(key, now + intervalMs); // ponytail: racing threads may both pass once, harmless for a log line
        return true;
    }
}
