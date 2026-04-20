package com.sourceasia.ratelimiter;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Full HTTP-level integration test. Spins up the real Spring Boot context
 * on a random port and fires concurrent requests through the embedded
 * Tomcat thread pool. This proves the whole stack — controller, validation,
 * service, exception handler — behaves correctly under parallel load.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class RateLimiterIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    @DisplayName("HTTP: 20 parallel POST /request → exactly 5 receive 200, 15 receive 429")
    void parallelHttpRequestsRespectLimit() throws InterruptedException {
        String userId = "integration-user-" + UUID.randomUUID();
        int n = 20;

        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(n);
        AtomicInteger ok = new AtomicInteger();
        AtomicInteger limited = new AtomicInteger();
        AtomicInteger other = new AtomicInteger();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        String body = "{\"user_id\":\"" + userId + "\",\"payload\":\"hello\"}";
        HttpEntity<String> entity = new HttpEntity<>(body, headers);

        for (int i = 0; i < n; i++) {
            pool.submit(() -> {
                try {
                    start.await();
                    ResponseEntity<String> resp = restTemplate.postForEntity("/request", entity, String.class);
                    int code = resp.getStatusCode().value();
                    if (code == 200) {
                        ok.incrementAndGet();
                    } else if (code == 429) {
                        limited.incrementAndGet();
                    } else {
                        other.incrementAndGet();
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    done.countDown();
                }
            });
        }

        start.countDown();
        assertTrue(done.await(20, TimeUnit.SECONDS), "Timed out waiting for HTTP responses");
        pool.shutdown();

        assertEquals(0, other.get(), "No unexpected status codes should appear");
        assertEquals(5, ok.get(), "Exactly 5 requests must receive 200 OK");
        assertEquals(15, limited.get(), "Exactly 15 requests must receive 429 Too Many Requests");
    }

    @Test
    @DisplayName("HTTP: missing user_id → 400 with validation error")
    void missingUserIdReturns400() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<String> entity = new HttpEntity<>("{\"payload\":\"oops\"}", headers);

        ResponseEntity<String> resp = restTemplate.postForEntity("/request", entity, String.class);

        assertEquals(400, resp.getStatusCode().value());
        assertTrue(resp.getBody() != null && resp.getBody().contains("validation_failed"),
                "Body should include validation_failed error");
    }

    @Test
    @DisplayName("HTTP: GET /stats returns per-user counters after activity")
    void statsReflectActivity() {
        String userId = "stats-user-" + UUID.randomUUID();

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        HttpEntity<String> entity = new HttpEntity<>(
                "{\"user_id\":\"" + userId + "\",\"payload\":\"x\"}", headers);

        for (int i = 0; i < 7; i++) {
            restTemplate.postForEntity("/request", entity, String.class);
        }

        ResponseEntity<String> stats = restTemplate.getForEntity("/stats?user_id=" + userId, String.class);
        assertEquals(200, stats.getStatusCode().value());

        String body = stats.getBody();
        assertTrue(body != null && body.contains(userId), "Stats response should mention the user");
        assertTrue(body.contains("\"allowed\":5"), "Should report 5 allowed");
        assertTrue(body.contains("\"blocked\":2"), "Should report 2 blocked");
    }
}
