package com.example.backend.config;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "osrm")
public class OsrmProperties {

    @NotBlank
    private String baseUrl = "http://localhost:5000";

    @Min(100)
    @Max(60000)
    private long timeoutMs = 30000;

    @Min(100)
    @Max(30000)
    private int connectTimeoutMs = 2000;

    @Min(100)
    @Max(30000)
    private long responseTimeoutMs = 8000;

    @Min(0)
    @Max(3)
    private int retries = 2;

    @Min(0)
    @Max(5000)
    private long retryBackoffMs = 250;

    private boolean iamEnabled;

    @Min(1)
    @Max(100)
    private int maxTableCandidates = 50;

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public long getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(long timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public int getConnectTimeoutMs() { return connectTimeoutMs; }
    public void setConnectTimeoutMs(int connectTimeoutMs) { this.connectTimeoutMs = connectTimeoutMs; }
    public long getResponseTimeoutMs() { return responseTimeoutMs; }
    public void setResponseTimeoutMs(long responseTimeoutMs) { this.responseTimeoutMs = responseTimeoutMs; }
    public int getRetries() { return retries; }
    public void setRetries(int retries) { this.retries = retries; }
    public long getRetryBackoffMs() { return retryBackoffMs; }
    public void setRetryBackoffMs(long retryBackoffMs) { this.retryBackoffMs = retryBackoffMs; }

    public boolean isIamEnabled() {
        return iamEnabled;
    }

    public void setIamEnabled(boolean iamEnabled) {
        this.iamEnabled = iamEnabled;
    }

    public int getMaxTableCandidates() {
        return maxTableCandidates;
    }

    public void setMaxTableCandidates(int maxTableCandidates) {
        this.maxTableCandidates = maxTableCandidates;
    }
}
