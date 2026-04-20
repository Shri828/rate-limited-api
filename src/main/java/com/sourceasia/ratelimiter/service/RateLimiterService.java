package com.sourceasia.ratelimiter.service;

import com.sourceasia.ratelimiter.exception.RateLimitExceededException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Sliding-window rate limiter backed by in-memory state.
 *
 * Concurrency strategy:
 *   - One ReentrantLock per user, lazily created via ConcurrentHashMap#computeIfAbsent.
 *   - Different users can be processed in parallel (no global synchronization).
 *   - Same user is fully serialized: the read-modify-write of the timestamp
 *     deque happens inside the lock, so race conditions are impossible.
 *   - ArrayDeque is intentionally not thread-safe; access is guarded by the lock.
 */
@Service
public class RateLimiterService {

    private static final Logger log = LoggerFactory.getLogger(RateLimiterService.class);

    private final int maxRequests;
    private final long windowMillis;

    private final ConcurrentHashMap<String, ReentrantLock> userLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Deque<Long>> userTimestamps = new ConcurrentHashMap<>();

    public RateLimiterService(
            @Value("${ratelimiter.max-requests-per-window:5}") int maxRequests,
            @Value("${ratelimiter.window-millis:60000}") long windowMillis) {
        this.maxRequests = maxRequests;
        this.windowMillis = windowMillis;
    }

    /**
     * Checks whether the user is allowed to make another request and, if so,
     * records the current timestamp atomically. Throws RateLimitExceededException
     * when the limit has been hit.
     */
    public void checkAndRecord(String userId) {
        ReentrantLock lock = userLocks.computeIfAbsent(userId, k -> new ReentrantLock());
        lock.lock();
        try {
            Deque<Long> deque = userTimestamps.computeIfAbsent(userId, k -> new ArrayDeque<>());
            long now = System.currentTimeMillis();
            long cutoff = now - windowMillis;

            while (!deque.isEmpty() && deque.peekFirst() <= cutoff) {
                deque.pollFirst();
            }

            if (deque.size() >= maxRequests) {
                long oldest = deque.peekFirst();
                long retryAfterMillis = Math.max(0, (oldest + windowMillis) - now);
                long retryAfterSeconds = Math.max(1, (long) Math.ceil(retryAfterMillis / 1000.0));
                throw new RateLimitExceededException(
                        "Rate limit exceeded: max " + maxRequests
                                + " requests per " + (windowMillis / 1000) + "s window",
                        retryAfterSeconds);
            }

            deque.offerLast(now);
        } finally {
            lock.unlock();
        }
    }

    /**
     * Returns the number of requests still inside the sliding window for the user.
     * Acquires the per-user lock for a consistent snapshot.
     */
    public int getCurrentWindowCount(String userId) {
        ReentrantLock lock = userLocks.get(userId);
        if (lock == null) {
            return 0;
        }
        lock.lock();
        try {
            Deque<Long> deque = userTimestamps.get(userId);
            if (deque == null || deque.isEmpty()) {
                return 0;
            }
            long cutoff = System.currentTimeMillis() - windowMillis;
            int count = 0;
            for (Long t : deque) {
                if (t > cutoff) {
                    count++;
                }
            }
            return count;
        } finally {
            lock.unlock();
        }
    }

    public Set<String> trackedUsers() {
        return userTimestamps.keySet();
    }

    /**
     * Periodically evicts expired timestamps and removes users whose deques are empty.
     *
     * Important: we deliberately do NOT remove entries from userLocks. If we did,
     * a concurrent request could create a fresh lock for the same userId while another
     * thread still holds the old one, allowing two threads to mutate the same deque
     * under different locks. Leaving locks in place keeps the algorithm correct.
     * Per-user locks are tiny (~80 bytes) so this is a fine trade-off.
     */
    @Scheduled(fixedRateString = "${ratelimiter.cleanup-interval-millis:300000}")
    public void cleanupExpiredTimestamps() {
        long start = System.currentTimeMillis();
        long cutoff = start - windowMillis;
        int usersScanned = 0;
        int usersEvicted = 0;

        for (String userId : userTimestamps.keySet()) {
            ReentrantLock lock = userLocks.get(userId);
            if (lock == null || !lock.tryLock()) {
                continue;
            }
            try {
                Deque<Long> deque = userTimestamps.get(userId);
                if (deque == null) {
                    continue;
                }
                while (!deque.isEmpty() && deque.peekFirst() <= cutoff) {
                    deque.pollFirst();
                }
                usersScanned++;
                if (deque.isEmpty()) {
                    userTimestamps.remove(userId);
                    usersEvicted++;
                }
            } finally {
                lock.unlock();
            }
        }

        if (usersScanned > 0) {
            log.debug("Cleanup pass: scanned={} evicted={} elapsedMs={}",
                    usersScanned, usersEvicted, System.currentTimeMillis() - start);
        }
    }

    public int getMaxRequests() {
        return maxRequests;
    }

    public long getWindowMillis() {
        return windowMillis;
    }
}
