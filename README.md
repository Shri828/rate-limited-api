# Rate-Limited API Service

A Spring Boot REST API that enforces per-user rate limiting using a sliding-window algorithm,
with concurrency-safe request tracking backed entirely in memory.

---

## Table of Contents

1. [Quick Start](#quick-start)
2. [API Reference](#api-reference)
3. [Design Decisions](#design-decisions)
4. [Concurrency Model](#concurrency-model)
5. [Project Structure](#project-structure)
6. [Configuration](#configuration)
7. [Running the Tests](#running-the-tests)
8. [Limitations](#limitations)
9. [What I Would Improve With More Time](#what-i-would-improve-with-more-time)

---

## Quick Start

### Prerequisites

- Java 17+
- Maven 3.8+

Install on macOS:

```bash
brew install openjdk@17 maven
sudo ln -sfn /opt/homebrew/opt/openjdk@17/libexec/openjdk.jdk \
             /Library/Java/JavaVirtualMachines/openjdk-17.jdk
echo 'export JAVA_HOME=/opt/homebrew/opt/openjdk@17' >> ~/.zshrc
source ~/.zshrc
```

### Run

```bash
git clone <your-repo-url>
cd rate-limited-api
mvn spring-boot:run
```

Server starts on **http://localhost:8080**.

### Quick smoke test

```bash
# Send 7 requests for the same user — first 5 succeed, last 2 are blocked
for i in {1..7}; do
  curl -s -o /dev/null -w "Request $i → HTTP %{http_code}\n" \
    -X POST http://localhost:8080/request \
    -H "Content-Type: application/json" \
    -d '{"user_id":"u1","payload":"hello"}'
done
```

Expected output:
```
Request 1 → HTTP 200
Request 2 → HTTP 200
Request 3 → HTTP 200
Request 4 → HTTP 200
Request 5 → HTTP 200
Request 6 → HTTP 429
Request 7 → HTTP 429
```

---

## API Reference

### `POST /request`

Accepts a user request and processes it if the user has not exceeded 5 requests in the last 60 seconds.

**Request body:**
```json
{
  "user_id": "alice",
  "payload": "anything here"
}
```

| Field | Type | Required | Description |
|---|---|---|---|
| `user_id` | string | yes | Unique identifier for the user |
| `payload` | any | no | Arbitrary data to be processed |

**Success — `200 OK`**
```json
{
  "success": true,
  "user_id": "alice",
  "payload_received": "anything here",
  "processed_at": "2026-04-20T10:30:00.000Z"
}
```

**Rate limit exceeded — `429 Too Many Requests`**

Response also includes the HTTP standard `Retry-After` header.

```json
{
  "error": "rate_limit_exceeded",
  "message": "Rate limit exceeded: max 5 requests per 60s window",
  "retry_after_seconds": 47
}
```

**Missing user_id — `400 Bad Request`**
```json
{
  "error": "validation_failed",
  "details": ["user_id: user_id is required"]
}
```

---

### `GET /stats`

Returns per-user request statistics.

**All users:**
```bash
curl http://localhost:8080/stats
```
```json
{
  "alice": {
    "allowed": 5,
    "blocked": 2,
    "total": 7,
    "current_window_count": 5,
    "last_request_at": "2026-04-20T10:30:00.000Z"
  },
  "bob": {
    "allowed": 3,
    "blocked": 0,
    "total": 3,
    "current_window_count": 3,
    "last_request_at": "2026-04-20T10:29:55.000Z"
  }
}
```

**Single user:**
```bash
curl "http://localhost:8080/stats?user_id=alice"
```

| Field | Description |
|---|---|
| `allowed` | Total requests successfully processed across all time |
| `blocked` | Total requests rejected by the rate limiter |
| `total` | `allowed + blocked` |
| `current_window_count` | Requests in the active 60-second sliding window right now |
| `last_request_at` | ISO-8601 timestamp of the most recent request attempt |

---

## Design Decisions

### 1. Sliding Window Log (not Fixed Window)

A fixed window resets at the top of every clock minute. This creates an edge case: a user can send 5 requests at 12:00:59 and another 5 at 12:01:00 — 10 requests within 2 seconds with no violation detected.

A **sliding window log** avoids this by looking back exactly 60 seconds from _now_ on every request. It is always fair and always accurate.

The implementation stores a `Deque<Long>` of request timestamps per user. On each request:
1. Evict all timestamps older than `now - 60s` from the front of the deque.
2. If `deque.size() >= 5` → reject.
3. Else → append `now` to the deque and allow.

Eviction from the front is O(k) where k is the number of expired entries — not O(n) over all timestamps.

### 2. Per-User `ReentrantLock` (not a global lock)

Every HTTP request runs on its own thread inside Tomcat's thread pool. With multiple threads, a naive `if (count < 5) { add }` is a classic **check-then-act race condition** — two threads can both read `count == 4` simultaneously and both get through, causing the window to exceed 5.

The fix: acquire a `ReentrantLock` per user before checking or modifying the deque. The lock is stored in a `ConcurrentHashMap<String, ReentrantLock>` and created atomically via `computeIfAbsent`.

This means:
- **Different users** can be processed fully in parallel — no global bottleneck.
- **Same user** is serialized, making the check-then-act block atomic.

A global `synchronized` block would also prevent races, but it would serialize _all_ users and destroy throughput under load.

### 3. `ConcurrentHashMap` for the outer maps

Both the `userLocks` and `userTimestamps` maps are `ConcurrentHashMap`. This ensures that two threads creating entries for two _different_ new users at the same time do not corrupt the map structure itself. `computeIfAbsent` on `ConcurrentHashMap` is atomic, so only one `ReentrantLock` instance is ever created per user.

### 4. `AtomicLong` for stat counters

The `allowed` and `blocked` counters in `UserStats` use `AtomicLong`, which relies on CPU-level Compare-And-Swap (CAS) instructions. This means stats updates are lock-free — they don't need the per-user `ReentrantLock` and don't contend with the critical section in the rate limiter.

### 5. Locks are never removed, only timestamps are

During the periodic cleanup task, expired timestamp entries are evicted and empty deques are removed from the map. However, the corresponding `ReentrantLock` is intentionally left in place.

If we removed the lock and a concurrent request re-created it via `computeIfAbsent`, two threads could hold different lock _instances_ for the same user — defeating the mutual exclusion entirely. The memory cost of keeping a lock object (~80 bytes) is far less than the correctness risk of removing it.

### 6. `retry_after_seconds` is calculated precisely

When a user is blocked, the rejection response includes exactly how many seconds until their oldest timestamp expires and frees up a slot. This is calculated from the deque's front: `(oldest_timestamp + 60000 - now) / 1000`. This is also surfaced in the standard HTTP `Retry-After` response header so clients that understand the spec can back off automatically.

### 7. Configuration over magic numbers

The rate limit parameters are externalized to `application.properties`:
```
ratelimiter.max-requests-per-window=5
ratelimiter.window-millis=60000
```
Changing the limit requires no recompile — just a config change (or an environment variable override in a container).

---

## Concurrency Model

```
Thread 1 (user: alice) ──────► lock(alice) ─► check ─► add ─► unlock(alice)
Thread 2 (user: alice) ─────────────────────── (blocked at lock) ─────────► check ─► add ─► unlock(alice)
Thread 3 (user: bob)   ──────► lock(bob)   ─► check ─► add ─► unlock(bob)
```

Threads 1 and 3 run in **true parallel** because they lock different users.  
Thread 2 waits only until Thread 1 releases `alice`'s lock — typically microseconds.

This is validated by the concurrency test suite: 20 threads targeting the same user are released simultaneously via `CountDownLatch`. The test asserts **exactly 5 of 20 requests succeed** on every run, with no flakiness over 50 iterations.

---

## Project Structure

```
rate-limited-api/
├── pom.xml
├── README.md
├── .gitignore
└── src/
    ├── main/
    │   ├── java/com/sourceasia/ratelimiter/
    │   │   ├── RateLimiterApplication.java          Entry point
    │   │   ├── controller/
    │   │   │   └── ApiController.java               POST /request, GET /stats
    │   │   ├── service/
    │   │   │   ├── RateLimiterService.java           Sliding window + per-user locks
    │   │   │   └── StatsService.java                Allowed/blocked counters
    │   │   ├── model/
    │   │   │   ├── RequestDto.java                  Incoming request body
    │   │   │   ├── UserStats.java                   Internal AtomicLong counters
    │   │   │   └── StatsDto.java                    GET /stats response shape
    │   │   └── exception/
    │   │       ├── RateLimitExceededException.java  Carries retry_after_seconds
    │   │       └── GlobalExceptionHandler.java      429 / 400 / 500 responses
    │   └── resources/
    │       └── application.properties
    └── test/
        └── java/com/sourceasia/ratelimiter/
            ├── RateLimiterIntegrationTest.java      Full HTTP stack tests
            └── service/
                └── RateLimiterServiceConcurrencyTest.java  Multi-threaded unit tests
```

---

## Configuration

All parameters can be overridden via environment variables using Spring Boot's relaxed binding
(e.g. `RATELIMITER_MAX_REQUESTS_PER_WINDOW=10`).

| Property | Default | Description |
|---|---|---|
| `server.port` | `8080` | HTTP port |
| `ratelimiter.max-requests-per-window` | `5` | Max requests per window per user |
| `ratelimiter.window-millis` | `60000` | Window size in milliseconds (60s) |
| `ratelimiter.cleanup-interval-millis` | `300000` | How often the cleanup task runs (5 min) |

---

## Running the Tests

```bash
mvn test
```

The test suite includes 7 tests across two classes:

| Test class | Tests |
|---|---|
| `RateLimiterServiceConcurrencyTest` | 20 parallel threads → exactly 5 allowed; 100 users in parallel → none blocked; 50-iteration stability check; cleanup eviction |
| `RateLimiterIntegrationTest` | 20 parallel HTTP requests → exactly 5×200 and 15×429; missing user_id → 400; stats accuracy after 7 requests |

Run with verbose output to see each test:
```bash
mvn test -Dsurefire.useFile=false
```

---

## Limitations

| Limitation | Impact | Production Fix |
|---|---|---|
| **In-memory state** | All rate limit data and stats are lost on restart | Use Redis sorted sets with `ZADD` / `ZREMRANGEBYSCORE` for persistence |
| **Single instance only** | Behind a load balancer, each instance has its own counters. A user hitting two different nodes could exceed 5/min | Centralize state in Redis; all instances share one data source |
| **No authentication** | Any caller can set any `user_id` and drain another user's quota | Authenticate requests (JWT / API keys) and derive `user_id` from the verified identity, not the request body |
| **Lock map grows unboundedly** | Every user who ever made a request has a permanent lock entry | Accept this trade-off (locks are tiny) or use a `WeakReference`-based cache |
| **No observability** | No metrics on request rates, latency, or error rates | Expose Micrometer + Prometheus metrics; add structured logging with request IDs |
| **Single-node clock** | Timestamps come from `System.currentTimeMillis()` on one machine | With Redis, use `TIME` command to get the server's clock — avoids OS-level clock drift |
| **No horizontal retry queue** | Blocked requests are simply rejected; clients must retry manually | Add a queue (e.g. RabbitMQ / SQS) to accept and buffer requests that exceed the limit, releasing them as the window slides |

---

## What I Would Improve With More Time

### 1. Redis-backed rate limiter

Replace the in-memory `ConcurrentHashMap` with a Redis sorted-set implementation:

```lua
-- Atomic Lua script run inside Redis (no race conditions possible)
local key    = KEYS[1]
local now    = tonumber(ARGV[1])
local window = tonumber(ARGV[2])
local limit  = tonumber(ARGV[3])

redis.call('ZREMRANGEBYSCORE', key, 0, now - window)
local count = redis.call('ZCARD', key)
if count >= limit then
  return 0
end
redis.call('ZADD', key, now, now)
redis.call('EXPIRE', key, math.ceil(window / 1000))
return 1
```

This is atomic, works across multiple app instances, and requires no application-side locking at all.

### 2. Structured logging and request tracing

Add a filter that generates a `request-id` UUID per request and threads it through MDC, so every log line for a request is correlated. Invaluable when debugging concurrency issues in production.

### 3. Metrics with Micrometer

Expose `ratelimiter.requests.allowed` and `ratelimiter.requests.blocked` as counters tagged by `user_id`. Wire to Prometheus + Grafana for dashboards. Add a histogram for request latency.

### 4. Docker + docker-compose

```dockerfile
FROM eclipse-temurin:17-jre-alpine
COPY target/rate-limited-api-1.0.0.jar app.jar
ENTRYPOINT ["java", "-jar", "/app.jar"]
```

With a `docker-compose.yml` that brings up both the app and a Redis instance, so the Redis-backed implementation works with a single command.

### 5. Deployment

Deploy to **Azure App Service** (as suggested) or **Render / Railway** using the Docker image above. Add a `/actuator/health` endpoint (Spring Boot Actuator) for the platform's health check.

### 6. Load testing

Add a [Gatling](https://gatling.io/) or [k6](https://k6.io/) scenario that simulates 1,000 concurrent users and verifies the rate limiter holds under real load, not just unit-test concurrency.
