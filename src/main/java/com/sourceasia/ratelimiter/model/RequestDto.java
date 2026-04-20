package com.sourceasia.ratelimiter.model;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;

public class RequestDto {

    @NotBlank(message = "user_id is required")
    @JsonProperty("user_id")
    private String userId;

    @JsonProperty("payload")
    private Object payload;

    public RequestDto() {
    }

    public RequestDto(String userId, Object payload) {
        this.userId = userId;
        this.payload = payload;
    }

    public String getUserId() {
        return userId;
    }

    public void setUserId(String userId) {
        this.userId = userId;
    }

    public Object getPayload() {
        return payload;
    }

    public void setPayload(Object payload) {
        this.payload = payload;
    }
}
