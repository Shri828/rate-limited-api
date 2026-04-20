package com.sourceasia.ratelimiter.exception;

/**
 * Thrown by RateLimiterService when a user has exhausted their quota
 * within the current sliding window. Carries the number of seconds the
 * client should wait before retrying so we can populate Retry-After.
 */
public class RateLimitExceededException extends RuntimeException {

    private final long retryAfterSeconds;

    public RateLimitExceededException(String message, long retryAfterSeconds) {
        super(message);
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public long getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
