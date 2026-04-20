package com.sourceasia.ratelimiter.service;

import com.sourceasia.ratelimiter.model.UserStats;
import org.springframework.stereotype.Service;

import java.util.Collections;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Tracks per-user allowed/blocked counters. All updates use AtomicLong
 * inside UserStats, so increments are lock-free and safe under concurrency.
 */
@Service
public class StatsService {

    private final ConcurrentHashMap<String, UserStats> stats = new ConcurrentHashMap<>();

    public void recordAllowed(String userId) {
        UserStats s = stats.computeIfAbsent(userId, k -> new UserStats());
        s.incrementAllowed();
        s.touch(System.currentTimeMillis());
    }

    public void recordBlocked(String userId) {
        UserStats s = stats.computeIfAbsent(userId, k -> new UserStats());
        s.incrementBlocked();
        s.touch(System.currentTimeMillis());
    }

    public UserStats getStats(String userId) {
        return stats.get(userId);
    }

    public Map<String, UserStats> snapshot() {
        return Collections.unmodifiableMap(stats);
    }
}
