package com.sourceasia.ratelimiter.model;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Internal per-user counters. Uses AtomicLong so increments are
 * safe under concurrent access without needing a lock.
 */
public class UserStats {

    private final AtomicLong allowed = new AtomicLong(0);
    private final AtomicLong blocked = new AtomicLong(0);
    private final AtomicLong lastRequestAtMillis = new AtomicLong(0);

    public long incrementAllowed() {
        return allowed.incrementAndGet();
    }

    public long incrementBlocked() {
        return blocked.incrementAndGet();
    }

    public void touch(long nowMillis) {
        lastRequestAtMillis.set(nowMillis);
    }

    public long getAllowed() {
        return allowed.get();
    }

    public long getBlocked() {
        return blocked.get();
    }

    public long getLastRequestAtMillis() {
        return lastRequestAtMillis.get();
    }
}
