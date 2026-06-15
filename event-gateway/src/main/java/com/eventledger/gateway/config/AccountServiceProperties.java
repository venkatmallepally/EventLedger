package com.eventledger.gateway.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "app.account-service")
public class AccountServiceProperties {

    private String url = "http://localhost:8001";
    private String internalApiKey = "internal-secret-key";
    private int timeoutSeconds = 5;

    public String getUrl() { return url; }
    public void setUrl(String url) { this.url = url; }
    public String getInternalApiKey() { return internalApiKey; }
    public void setInternalApiKey(String internalApiKey) { this.internalApiKey = internalApiKey; }
    public int getTimeoutSeconds() { return timeoutSeconds; }
    public void setTimeoutSeconds(int timeoutSeconds) { this.timeoutSeconds = timeoutSeconds; }
}
