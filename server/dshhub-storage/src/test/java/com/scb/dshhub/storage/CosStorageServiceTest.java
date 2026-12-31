package com.scb.dshhub.storage;

import org.junit.jupiter.api.Test;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.DeleteObjectRequest;
import software.amazon.awssdk.services.s3.model.DeleteObjectResponse;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.HeadObjectRequest;
import software.amazon.awssdk.services.s3.model.HeadObjectResponse;
import software.amazon.awssdk.services.s3.model.NoSuchKeyException;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.PutObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CosStorageServiceTest {

    @Test
    void shouldMapCosPropertiesToS3CompatibleProperties() {
        CosStorageProperties properties = validProperties();
        properties.setPublicEndpoint("https://cdn.example.com");

        S3StorageProperties mapped = properties.toS3StorageProperties();

        assertThat(mapped.getEndpoint()).isEqualTo("https://cos.ap-guangzhou.myqcloud.com");
        assertThat(mapped.getPublicEndpoint()).isEqualTo("https://cdn.example.com");
        assertThat(mapped.getBucket()).isEqualTo("dshhub-1250000000");
        assertThat(mapped.getAccessKey()).isEqualTo("cos-secret-id");
        assertThat(mapped.getSecretKey()).isEqualTo("cos-secret-key");
        assertThat(mapped.getRegion()).isEqualTo("ap-guangzhou");
        assertThat(mapped.isForcePathStyle()).isTrue();
        assertThat(mapped.isDisableChunkedEncoding()).isTrue();
        assertThat(mapped.isAutoCreateBucket()).isFalse();
        assertThat(mapped.getPresignExpiry()).isEqualTo(Duration.ofMinutes(10));
    }

    @Test
    void shouldRejectIncompleteCosConfiguration() {
        assertThatThrownBy(() -> missingEndpoint().toS3StorageProperties())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("dshhub.storage.cos.endpoint");
        assertThatThrownBy(() -> {
            CosStorageProperties properties = validProperties();
            properties.setBucket("");
            properties.toS3StorageProperties();
        }).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("dshhub.storage.cos.bucket");
        assertThatThrownBy(() -> {
            CosStorageProperties properties = validProperties();
            properties.setSecretId(null);
            properties.toS3StorageProperties();
        }).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("dshhub.storage.cos.secret-id");
        assertThatThrownBy(() -> {
            CosStorageProperties properties = validProperties();
            properties.setSecretKey(null);
            properties.toS3StorageProperties();
        }).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("dshhub.storage.cos.secret-key");
    }

    @Test
    void putObjectShouldWriteToCosBucketWithReplayableBody() {
        S3Client client = mock(S3Client.class);
        when(client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenAnswer(invocation -> {
                    PutObjectRequest request = invocation.getArgument(0);
                    assertThat(request.bucket()).isEqualTo("dshhub-1250000000");
                    assertThat(request.key()).isEqualTo("dsh-audit/u1/s1/abc.zip");
                    assertThat(request.contentType()).isEqualTo("application/zip");
                    assertThat(request.contentLength()).isEqualTo(5L);
                    RequestBody body = invocation.getArgument(1);
                    try (InputStream input = body.contentStreamProvider().newStream()) {
                        assertThat(new String(input.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("hello");
                    }
                    return PutObjectResponse.builder().build();
                });
        TestableCosStorageService service = new TestableCosStorageService(validProperties(), client,
                mock(S3Presigner.class));

        service.init();
        byte[] content = "hello".getBytes(StandardCharsets.UTF_8);
        service.putObject("dsh-audit/u1/s1/abc.zip", new ByteArrayInputStream(content),
                content.length, "application/zip");

        verify(client).putObject(any(PutObjectRequest.class), any(RequestBody.class));
    }

    @Test
    void getObjectDeleteAndExistsShouldTargetCosObject() throws Exception {
        S3Client client = mock(S3Client.class);
        when(client.getObject(any(GetObjectRequest.class)))
                .thenReturn(new software.amazon.awssdk.core.ResponseInputStream<>(
                        GetObjectResponse.builder().build(),
                        new ByteArrayInputStream("zip".getBytes(StandardCharsets.UTF_8))));
        when(client.deleteObject(any(DeleteObjectRequest.class)))
                .thenReturn(DeleteObjectResponse.builder().build());
        var headResponse = HeadObjectResponse.builder().contentLength(3L).contentType("application/zip")
                .lastModified(Instant.parse("2026-12-28T00:00:00Z")).build();
        when(client.headObject(any(HeadObjectRequest.class)))
                .thenReturn(headResponse)
                .thenReturn(headResponse)
                .thenThrow(NoSuchKeyException.builder().message("missing").build())
                .thenThrow(S3Exception.builder().statusCode(503).message("unavailable").build());
        TestableCosStorageService service = new TestableCosStorageService(validProperties(), client,
                mock(S3Presigner.class));
        service.init();

        try (InputStream input = service.getObject("dsh-audit/u1/s1/abc.zip")) {
            assertThat(new String(input.readAllBytes(), StandardCharsets.UTF_8)).isEqualTo("zip");
        }
        assertThat(service.exists("dsh-audit/u1/s1/abc.zip")).isTrue();
        assertThat(service.getMetadata("dsh-audit/u1/s1/abc.zip").size()).isEqualTo(3L);
        service.deleteObject("dsh-audit/u1/s1/abc.zip");
        assertThat(service.exists("dsh-audit/u1/s1/abc.zip")).isFalse();
        assertThatThrownBy(() -> service.exists("dsh-audit/u1/s1/abc.zip"))
                .isInstanceOf(StorageAccessException.class).extracting("operation").isEqualTo("exists");
        verify(client).deleteObject(any(DeleteObjectRequest.class));
    }

    @Test
    void failuresShouldBeWrappedAsStorageAccessException() {
        S3Client client = mock(S3Client.class);
        when(client.putObject(any(PutObjectRequest.class), any(RequestBody.class)))
                .thenThrow(S3Exception.builder().statusCode(503).message("cos unavailable").build());
        when(client.getObject(any(GetObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(503).message("cos unavailable").build());
        when(client.headObject(any(HeadObjectRequest.class)))
                .thenThrow(S3Exception.builder().statusCode(503).message("cos unavailable").build());
        TestableCosStorageService service = new TestableCosStorageService(validProperties(), client,
                mock(S3Presigner.class));
        service.init();

        assertThatThrownBy(() -> service.putObject("dsh-audit/u1/s1/abc.zip",
                new ByteArrayInputStream(new byte[]{1}), 1, "application/zip"))
                .isInstanceOf(StorageAccessException.class).extracting("operation").isEqualTo("putObject");
        assertThatThrownBy(() -> service.getObject("dsh-audit/u1/s1/abc.zip"))
                .isInstanceOf(StorageAccessException.class).extracting("operation").isEqualTo("getObject");
        assertThatThrownBy(() -> service.getMetadata("dsh-audit/u1/s1/abc.zip"))
                .isInstanceOf(StorageAccessException.class).extracting("operation").isEqualTo("getMetadata");
    }

    private CosStorageProperties validProperties() {
        CosStorageProperties properties = new CosStorageProperties();
        properties.setEndpoint("https://cos.ap-guangzhou.myqcloud.com");
        properties.setBucket("dshhub-1250000000");
        properties.setSecretId("cos-secret-id");
        properties.setSecretKey("cos-secret-key");
        properties.setRegion("ap-guangzhou");
        return properties;
    }

    private CosStorageProperties missingEndpoint() {
        CosStorageProperties properties = validProperties();
        properties.setEndpoint("");
        return properties;
    }

    private static final class TestableCosStorageService extends CosStorageService {
        private final S3Client client;
        private final S3Presigner presigner;

        private TestableCosStorageService(CosStorageProperties properties, S3Client client, S3Presigner presigner) {
            super(properties);
            this.client = client;
            this.presigner = presigner;
        }

        @Override
        protected S3Client buildS3Client(ApacheHttpClient.Builder httpClientBuilder) {
            return client;
        }

        @Override
        S3Presigner buildPresigner() {
            return presigner;
        }
    }
}
