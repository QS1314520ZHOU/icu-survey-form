package com.icu.survey.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "icu")
public class SurveyProperties {
    private String baseUrl = "http://127.0.0.1:8000";
    private boolean proxyAutofill = true;
    private int connectTimeoutMs = 8000;
    private int readTimeoutMs = 30000;

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public boolean isProxyAutofill() {
        return proxyAutofill;
    }

    public void setProxyAutofill(boolean proxyAutofill) {
        this.proxyAutofill = proxyAutofill;
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public int getReadTimeoutMs() {
        return readTimeoutMs;
    }

    public void setReadTimeoutMs(int readTimeoutMs) {
        this.readTimeoutMs = readTimeoutMs;
    }
}
