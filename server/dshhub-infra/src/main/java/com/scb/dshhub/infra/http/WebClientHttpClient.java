package com.scb.dshhub.infra.http;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientResponseException;
import reactor.core.publisher.Mono;
import org.springframework.web.util.UriComponentsBuilder;

import java.net.URI;
import java.time.Duration;

public class WebClientHttpClient implements HttpClient {

    private static final Logger log = LoggerFactory.getLogger(WebClientHttpClient.class);

    private final WebClient webClient;

    public WebClientHttpClient(WebClient webClient) {
        this.webClient = webClient;
    }

    /**
     * 按「调用方已经编好码」的方式构造 URI。
     *
     * <p>WebClient 的 {@code uri(String)} 会把参数当 URI 模板再编码一遍：npm 私服适配器为了表达
     * scope 包名，已经把 {@code @scope/name} 编成 {@code %40scope%2Fname}，这里再过一道就变成
     * {@code %2540scope%252Fname}，私服按非法包名回 400，索引构建随之把版本判成「分发来源无法确定」。
     * 因此用 {@code build(true)} 明确表示「不再编码」，只把字符串解析成 URI。
     */
    private static URI toUri(String uri) {
        return UriComponentsBuilder.fromUriString(uri).build(true).toUri();
    }

    @Override
    public <T> T get(String uri, Class<T> responseType) {
        log.debug("GET {}", uri);
        try {
            return webClient.get()
                    .uri(toUri(uri))
                    .retrieve()
                    .bodyToMono(responseType)
                    .block();
        } catch (WebClientResponseException e) {
            throw new HttpClientException(e.getStatusCode().value(), e.getResponseBodyAsString());
        } catch (Exception e) {
            throw new HttpClientException("GET " + uri + " failed", e);
        }
    }

    @Override
    public <T> T post(String uri, Object body, Class<T> responseType) {
        return post(uri, body, new HttpHeaders(), responseType);
    }

    @Override
    public <T> T post(String uri, Object body, HttpHeaders headers, Class<T> responseType) {
        log.debug("POST {}", uri);
        try {
            return webClient.post()
                    .uri(toUri(uri))
                    .headers(httpHeaders -> httpHeaders.addAll(headers))
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .retrieve()
                    .bodyToMono(responseType)
                    .block();
        } catch (WebClientResponseException e) {
            throw new HttpClientException(e.getStatusCode().value(), e.getResponseBodyAsString());
        } catch (Exception e) {
            throw new HttpClientException("POST " + uri + " failed", e);
        }
    }

    @Override
    public <T> T postMultipart(String uri, MultiValueMap<String, Object> parts, Class<T> responseType) {
        return postMultipart(uri, parts, new HttpHeaders(), responseType);
    }

    @Override
    public <T> T postMultipart(String uri,
                               MultiValueMap<String, Object> parts,
                               HttpHeaders headers,
                               Class<T> responseType) {
        log.debug("POST multipart {}", uri);
        try {
            return webClient.post()
                    .uri(toUri(uri))
                    .headers(httpHeaders -> httpHeaders.addAll(headers))
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(BodyInserters.fromMultipartData(parts))
                    .retrieve()
                    .bodyToMono(responseType)
                    .block();
        } catch (WebClientResponseException e) {
            throw new HttpClientException(e.getStatusCode().value(), e.getResponseBodyAsString());
        } catch (Exception e) {
            throw new HttpClientException("POST multipart " + uri + " failed", e);
        }
    }

    @Override
    public <T> T put(String uri, Object body, HttpHeaders headers, Duration timeout, Class<T> responseType) {
        log.debug("PUT {}", uri);
        try {
            return webClient.put()
                    .uri(toUri(uri))
                    .headers(httpHeaders -> httpHeaders.addAll(headers))
                    .contentType(MediaType.APPLICATION_JSON)
                    .bodyValue(body)
                    .exchangeToMono(response -> {
                        HttpStatusCode status = response.statusCode();
                        if (status.is2xxSuccessful()) {
                            return response.bodyToMono(responseType);
                        }
                        return response.bodyToMono(String.class)
                                .defaultIfEmpty("")
                                .flatMap(errorBody -> Mono.error(
                                        new HttpClientException(status.value(), errorBody)));
                    })
                    .block(timeout);
        } catch (HttpClientException e) {
            throw e;
        } catch (Exception e) {
            throw new HttpClientException("PUT " + uri + " failed", e);
        }
    }

    @Override
    public boolean isHealthy(String healthUri) {
        try {
            webClient.get()
                    .uri(toUri(healthUri))
                    .retrieve()
                    .toBodilessEntity()
                    .block(Duration.ofSeconds(5));
            return true;
        } catch (Exception e) {
            log.warn("Health check failed for {}: {}", healthUri, e.getMessage());
            return false;
        }
    }
}
