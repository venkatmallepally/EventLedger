package com.eventledger.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app.rate-limit")
public class RateLimitProperties {

    private int capacity = 60;
    private int refillTokens = 60;
    private int refillPeriodSeconds = 60;

    public int getCapacity() { return capacity; }
    public void setCapacity(int capacity) { this.capacity = capacity; }
    public int getRefillTokens() { return refillTokens; }
    public void setRefillTokens(int refillTokens) { this.refillTokens = refillTokens; }
    public int getRefillPeriodSeconds() { return refillPeriodSeconds; }
    public void setRefillPeriodSeconds(int s) { this.refillPeriodSeconds = s; }
}
