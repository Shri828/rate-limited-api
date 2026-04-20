package com.sourceasia.ratelimiter.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonInclude(JsonInclude.Include.NON_NULL)
public class StatsDto {

    @JsonProperty("allowed")
    private long allowed;

    @JsonProperty("blocked")
    private long blocked;

    @JsonProperty("total")
    private long total;

    @JsonProperty("current_window_count")
    private int currentWindowCount;

    @JsonProperty("last_request_at")
    private String lastRequestAt;

    public StatsDto() {
    }

    public StatsDto(long allowed, long blocked, int currentWindowCount, String lastRequestAt) {
        this.allowed = allowed;
        this.blocked = blocked;
        this.total = allowed + blocked;
        this.currentWindowCount = currentWindowCount;
        this.lastRequestAt = lastRequestAt;
    }

    public long getAllowed() {
        return allowed;
    }

    public void setAllowed(long allowed) {
        this.allowed = allowed;
        this.total = this.allowed + this.blocked;
    }

    public long getBlocked() {
        return blocked;
    }

    public void setBlocked(long blocked) {
        this.blocked = blocked;
        this.total = this.allowed + this.blocked;
    }

    public long getTotal() {
        return total;
    }

    public int getCurrentWindowCount() {
        return currentWindowCount;
    }

    public void setCurrentWindowCount(int currentWindowCount) {
        this.currentWindowCount = currentWindowCount;
    }

    public String getLastRequestAt() {
        return lastRequestAt;
    }

    public void setLastRequestAt(String lastRequestAt) {
        this.lastRequestAt = lastRequestAt;
    }
}
