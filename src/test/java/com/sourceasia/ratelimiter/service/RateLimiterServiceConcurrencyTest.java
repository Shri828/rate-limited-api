package com.sourceasia.ratelimiter.service;

import com.sourceasia.ratelimiter.exception.RateLimitExceededException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Direct multi-threaded test of RateLimiterService. Demonstrates that the
 * per-user ReentrantLock prevents the classic "check-then-act" race when
 * many threads target the same user simultaneously.
 */
class RateLimiterServiceConcurrencyTest {

    private static final int MAX_REQUESTS = 5;
    private static final long WINDOW_MILLIS = 60_000L;

    @Test
    @DisplayName("20 parallel requests for one user → exactly 5 allowed, 15 blocked")
    void exactlyFiveOfTwentyParallelRequestsAreAllowed() throws InterruptedException {
        runBurstScenario("user-1", 20);
    }

    @Test
    @DisplayName("100 users × 5 requests in parallel → none are blocked")
    void differentUsersDoNotBlockEachOther() throws InterruptedException {
        RateLimiterService limiter = new RateLimiterService(MAX_REQUESTS, WINDOW_MILLIS);
        int users = 100;
        int requestsPerUser = MAX_REQUESTS;
        int totalRequests = users * requestsPerUser;

        ExecutorService pool = Executors.newFixedThreadPool(32);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(totalRequests);
        AtomicInteger allowed = new AtomicInteger();
        AtomicInteger blocked = new AtomicInteger();

        for (int u = 0; u < users; u++) {
            String userId = "user-" + u;
            for (int r = 0; r < requestsPerUser; r++) {
                pool.submit(() -> {
                    try {
                        start.await();
                        limiter.checkAndRecord(userId);
                        allowed.incrementAndGet();
                    } catch (RateLimitExceededException e) {
                        blocked.incrementAndGet();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    } finally {
                        done.countDown();
                    }
                });
            }
        }

        start.countDown();
        assertTrue(done.await(15, TimeUnit.SECONDS), "Timed out waiting for tasks");
        pool.shutdown();

        assertEquals(totalRequests, allowed.get(),
                "Each user should have all 5 requests allowed; users are independent");
        assertEquals(0, blocked.get(), "No requests should be blocked");
    }

    @Test
    @DisplayName("Burst scenario is stable across 50 iterations (no flakiness)")
    void runsConsistentlyOverManyIterations() throws InterruptedException {
        for (int i = 0; i < 50; i++) {
            runBurstScenario("user-iteration-" + i, 20);
        }
    }

    @Test
    @DisplayName("Cleanup task removes users whose timestamps have all expired")
    void cleanupRemovesIdleUsers() throws InterruptedException {
        RateLimiterService limiter = new RateLimiterService(MAX_REQUESTS, 50L);
        limiter.checkAndRecord("transient-user");
        assertTrue(limiter.trackedUsers().contains("transient-user"));

        Thread.sleep(75L);

        limiter.cleanupExpiredTimestamps();
        assertEquals(false, limiter.trackedUsers().contains("transient-user"),
                "User should be evicted after their window has fully expired");
    }

    private void runBurstScenario(String userId, int threadCount) throws InterruptedException {
        RateLimiterService limiter = new RateLimiterService(MAX_REQUESTS, WINDOW_MILLIS);

        ExecutorService pool = Executors.newFixedThreadPool(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threadCount);
        AtomicInteger allowed = new AtomicInteger();
        AtomicInteger blocked = new AtomicInteger();

        for (int i = 0; i < threadCount; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    limiter.checkAndRecord(userId);
                    allowed.incrementAndGet();
                } catch (RateLimitExceededException e) {
                    blocked.incrementAndGet();
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        start.countDown();
        assertTrue(done.await(10, TimeUnit.SECONDS), "Timed out waiting for tasks");
        pool.shutdown();

        assertEquals(MAX_REQUESTS, allowed.get(),
                "Exactly " + MAX_REQUESTS + " requests must be allowed for user " + userId);
        assertEquals(threadCount - MAX_REQUESTS, blocked.get(),
                "Exactly " + (threadCount - MAX_REQUESTS) + " requests must be blocked for user " + userId);
    }
}
