package com.exe101.exe.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Data
@Configuration
@ConfigurationProperties(prefix = "app.ai-cloud")
public class AiCloudProperties {
    private String baseUrl;
    private String apiKey;
    private String backupApiKey;
    private String model;
    private String backupModel;
    private int timeoutSeconds;
    private Integer maxTokens;
}