package com.sourceasia.ratelimiter.controller;

import com.sourceasia.ratelimiter.exception.RateLimitExceededException;
import com.sourceasia.ratelimiter.model.RequestDto;
import com.sourceasia.ratelimiter.model.StatsDto;
import com.sourceasia.ratelimiter.model.UserStats;
import com.sourceasia.ratelimiter.service.RateLimiterService;
import com.sourceasia.ratelimiter.service.StatsService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class ApiController {

    private final RateLimiterService rateLimiter;
    private final StatsService statsService;

    public ApiController(RateLimiterService rateLimiter, StatsService statsService) {
        this.rateLimiter = rateLimiter;
        this.statsService = statsService;
    }

    @PostMapping("/request")
    public ResponseEntity<Map<String, Object>> handleRequest(@Valid @RequestBody RequestDto request) {
        String userId = request.getUserId();
        try {
            rateLimiter.checkAndRecord(userId);
            statsService.recordAllowed(userId);

            Map<String, Object> body = new LinkedHashMap<>();
            body.put("success", true);
            body.put("user_id", userId);
            body.put("payload_received", request.getPayload());
            body.put("processed_at", Instant.now().toString());
            return ResponseEntity.ok(body);
        } catch (RateLimitExceededException ex) {
            statsService.recordBlocked(userId);
            throw ex;
        }
    }

    @GetMapping("/stats")
    public Map<String, StatsDto> getStats(@RequestParam(name = "user_id", required = false) String userId) {
        Map<String, StatsDto> result = new LinkedHashMap<>();
        Map<String, UserStats> all = statsService.snapshot();

        if (userId != null) {
            UserStats s = all.get(userId);
            if (s != null) {
                result.put(userId, toDto(userId, s));
            }
            return result;
        }

        for (Map.Entry<String, UserStats> e : all.entrySet()) {
            result.put(e.getKey(), toDto(e.getKey(), e.getValue()));
        }
        return result;
    }

    private StatsDto toDto(String userId, UserStats s) {
        int currentCount = rateLimiter.getCurrentWindowCount(userId);
        String lastAt = s.getLastRequestAtMillis() == 0
                ? null
                : Instant.ofEpochMilli(s.getLastRequestAtMillis()).toString();
        return new StatsDto(s.getAllowed(), s.getBlocked(), currentCount, lastAt);
    }
}
