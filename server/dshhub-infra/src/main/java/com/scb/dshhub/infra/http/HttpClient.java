package com.scb.dshhub.infra.http;

import org.springframework.http.HttpHeaders;
import org.springframework.util.MultiValueMap;

import java.time.Duration;

public interface HttpClient {

    <T> T get(String uri, Class<T> responseType);

    default <T> T post(String uri, Object body, Class<T> responseType) {
        return post(uri, body, new HttpHeaders(), responseType);
    }

    <T> T post(String uri, Object body, HttpHeaders headers, Class<T> responseType);

    <T> T postMultipart(String uri, MultiValueMap<String, Object> parts, Class<T> responseType);

    <T> T postMultipart(String uri, MultiValueMap<String, Object> parts, HttpHeaders headers, Class<T> responseType);

    /**
     * 发送 JSON PUT；非 2xx 响应以 {@link HttpClientException} 抛出（statusCode 为实际状态码，
     * responseBody 为响应体），网络/超时失败同样抛 {@link HttpClientException}（statusCode 为 0）。
     */
    default <T> T put(String uri, Object body, HttpHeaders headers, Duration timeout, Class<T> responseType) {
        throw new UnsupportedOperationException("PUT is not supported by " + getClass().getSimpleName());
    }

    boolean isHealthy(String healthUri);
}
