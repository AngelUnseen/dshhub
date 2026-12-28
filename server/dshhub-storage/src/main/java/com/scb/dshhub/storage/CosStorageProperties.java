package com.scb.dshhub.storage;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 腾讯云 COS 配置（走 COS 的 S3 兼容协议）。
 * SecretId 对应 S3 的 accessKey，bucket 需含 appid 后缀（如 dshhub-1250000000）并预先创建。
 */
@Component
@ConfigurationProperties(prefix = "dshhub.storage.cos")
public class CosStorageProperties {
    private String endpoint;
    private String publicEndpoint;
    private String bucket;
    private String secretId;
    private String secretKey;
    private String region = "ap-guangzhou";
    private boolean forcePathStyle = true;
    private boolean disableChunkedEncoding = true;
    private Duration presignExpiry = Duration.ofMinutes(10);
    private Integer maxConnections = 100;
    private Duration connectionAcquisitionTimeout = Duration.ofSeconds(2);
    private Duration apiCallAttemptTimeout = Duration.ofSeconds(10);
    private Duration apiCallTimeout = Duration.ofSeconds(30);

    public String getEndpoint() { return endpoint; }
    public void setEndpoint(String endpoint) { this.endpoint = endpoint; }
    public String getPublicEndpoint() { return publicEndpoint; }
    public void setPublicEndpoint(String publicEndpoint) { this.publicEndpoint = publicEndpoint; }
    public String getBucket() { return bucket; }
    public void setBucket(String bucket) { this.bucket = bucket; }
    public String getSecretId() { return secretId; }
    public void setSecretId(String secretId) { this.secretId = secretId; }
    public String getSecretKey() { return secretKey; }
    public void setSecretKey(String secretKey) { this.secretKey = secretKey; }
    public String getRegion() { return region; }
    public void setRegion(String region) { this.region = region; }
    public boolean isForcePathStyle() { return forcePathStyle; }
    public void setForcePathStyle(boolean forcePathStyle) { this.forcePathStyle = forcePathStyle; }
    public boolean isDisableChunkedEncoding() { return disableChunkedEncoding; }
    public void setDisableChunkedEncoding(boolean disableChunkedEncoding) { this.disableChunkedEncoding = disableChunkedEncoding; }
    public Duration getPresignExpiry() { return presignExpiry; }
    public void setPresignExpiry(Duration presignExpiry) { this.presignExpiry = presignExpiry; }
    public Integer getMaxConnections() { return maxConnections; }
    public void setMaxConnections(Integer maxConnections) { this.maxConnections = maxConnections; }
    public Duration getConnectionAcquisitionTimeout() { return connectionAcquisitionTimeout; }
    public void setConnectionAcquisitionTimeout(Duration connectionAcquisitionTimeout) { this.connectionAcquisitionTimeout = connectionAcquisitionTimeout; }
    public Duration getApiCallAttemptTimeout() { return apiCallAttemptTimeout; }
    public void setApiCallAttemptTimeout(Duration apiCallAttemptTimeout) { this.apiCallAttemptTimeout = apiCallAttemptTimeout; }
    public Duration getApiCallTimeout() { return apiCallTimeout; }
    public void setApiCallTimeout(Duration apiCallTimeout) { this.apiCallTimeout = apiCallTimeout; }

    /** 映射到 S3 兼容客户端属性；COS 桶由控制台预先创建，不自动建桶。 */
    public S3StorageProperties toS3StorageProperties() {
        if (endpoint == null || endpoint.isBlank()) {
            throw new IllegalArgumentException("dshhub.storage.cos.endpoint is required");
        }
        if (bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("dshhub.storage.cos.bucket is required");
        }
        if (secretId == null || secretId.isBlank()) {
            throw new IllegalArgumentException("dshhub.storage.cos.secret-id is required");
        }
        if (secretKey == null || secretKey.isBlank()) {
            throw new IllegalArgumentException("dshhub.storage.cos.secret-key is required");
        }
        S3StorageProperties properties = new S3StorageProperties();
        properties.setEndpoint(endpoint);
        properties.setPublicEndpoint(publicEndpoint);
        properties.setBucket(bucket);
        properties.setAccessKey(secretId);
        properties.setSecretKey(secretKey);
        properties.setRegion(region);
        properties.setForcePathStyle(forcePathStyle);
        properties.setDisableChunkedEncoding(disableChunkedEncoding);
        properties.setAutoCreateBucket(false);
        properties.setPresignExpiry(presignExpiry);
        properties.setMaxConnections(maxConnections);
        properties.setConnectionAcquisitionTimeout(connectionAcquisitionTimeout);
        properties.setApiCallAttemptTimeout(apiCallAttemptTimeout);
        properties.setApiCallTimeout(apiCallTimeout);
        return properties;
    }
}
