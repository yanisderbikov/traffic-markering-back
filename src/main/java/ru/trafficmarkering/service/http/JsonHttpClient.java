package ru.trafficmarkering.service.http;

import lombok.extern.log4j.Log4j2;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.MultiValueMap;
import org.springframework.util.StringUtils;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.stream.Collectors;

@Component
@Log4j2
public class JsonHttpClient {

    private static final ParameterizedTypeReference<Map<String, Object>> JSON_MAP =
            new ParameterizedTypeReference<>() {
            };
    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int READ_TIMEOUT_MS = 10_000;
    private static final int MAX_ERROR_BODY = 300;

    private final RestClient restClient = RestClient.builder()
            .requestFactory(requestFactory())
            .build();

    private static ClientHttpRequestFactory requestFactory() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(CONNECT_TIMEOUT_MS);
        factory.setReadTimeout(READ_TIMEOUT_MS);
        return factory;
    }

    public Map<String, Object> postForm(String url, MultiValueMap<String, String> form, String platformName) {
        try {
            return requireBody(restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .accept(MediaType.APPLICATION_JSON)
                    .body(encodeForm(form))
                    .retrieve()
                    .body(JSON_MAP), platformName);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            logFailure(platformName, url, e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    platformName + " не ответил на запрос, попробуйте позже", e);
        }
    }

    public Map<String, Object> postJson(String url, Object body, String bearerToken, String platformName) {
        try {
            RestClient.RequestBodySpec spec = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON);
            if (StringUtils.hasText(bearerToken)) {
                spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken);
            }
            return requireBody(spec.body(body).retrieve().body(JSON_MAP), platformName);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            logFailure(platformName, url, e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    platformName + " не ответил на запрос, попробуйте позже", e);
        }
    }

    public Map<String, Object> getJson(String url, String bearerToken, String platformName) {
        try {
            RestClient.RequestHeadersSpec<?> spec = restClient.get()
                    .uri(url)
                    .accept(MediaType.APPLICATION_JSON);
            if (StringUtils.hasText(bearerToken)) {
                spec = spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerToken);
            }
            return requireBody(spec.retrieve().body(JSON_MAP), platformName);
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            logFailure(platformName, url, e);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    platformName + " не отдал данные, попробуйте позже", e);
        }
    }

    /**
     * В адресе бывают секреты (client_secret и токены креаторов у Instagram, key у YouTube), поэтому адрес
     * и причину пишем через маску. Само исключение логгеру не отдаём: у таймаута в сообщении
     * «I/O error on GET request for "…"» тот же адрес целиком, и стектрейс вывел бы его без маски.
     */
    private static void logFailure(String platformName, String url, Exception e) {
        String reason = e instanceof RestClientResponseException response
                ? "HTTP " + response.getStatusCode().value() + " " + abbreviate(response.getResponseBodyAsString())
                : e.getClass().getSimpleName() + ": " + e.getMessage();
        log.error("Запрос к {} не удался: {} — {}", platformName, UrlSecrets.mask(url), UrlSecrets.mask(reason));
    }

    private static String abbreviate(String body) {
        if (body == null || body.isBlank()) {
            return "без описания";
        }
        String compact = body.replaceAll("\\s+", " ").trim();
        return compact.length() > MAX_ERROR_BODY ? compact.substring(0, MAX_ERROR_BODY) + "…" : compact;
    }

    private static byte[] encodeForm(MultiValueMap<String, String> form) {
        return form.entrySet().stream()
                .flatMap(entry -> entry.getValue().stream()
                        .map(value -> URLEncoder.encode(entry.getKey(), StandardCharsets.UTF_8)
                                + "=" + URLEncoder.encode(value, StandardCharsets.UTF_8)))
                .collect(Collectors.joining("&"))
                .getBytes(StandardCharsets.UTF_8);
    }

    private Map<String, Object> requireBody(Map<String, Object> body, String platformName) {
        if (body == null || body.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                    platformName + " вернул пустой ответ, попробуйте позже");
        }
        return body;
    }
}
