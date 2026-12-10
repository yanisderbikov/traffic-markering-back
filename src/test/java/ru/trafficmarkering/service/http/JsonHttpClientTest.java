package ru.trafficmarkering.service.http;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** HTTP-клиент площадок против локальной заглушки: без сети, на случайном порту */
class JsonHttpClientTest {

    private final JsonHttpClient client = new JsonHttpClient();
    private final AtomicReference<Recorded> last = new AtomicReference<>();

    private HttpServer server;
    private String base;

    record Recorded(String method, String query, String contentType, String authorization, String body) {
    }

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/ok", exchange -> respond(exchange, 200, "{\"access_token\":\"t-1\",\"n\":5}"));
        server.createContext("/empty", exchange -> respond(exchange, 200, "{}"));
        server.createContext("/fail", exchange -> respond(exchange, 500, "{\"error\":\"boom\"}"));
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    private void respond(HttpExchange exchange, int status, String body) throws IOException {
        last.set(new Recorded(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getRawQuery(),
                exchange.getRequestHeaders().getFirst("Content-Type"),
                exchange.getRequestHeaders().getFirst("Authorization"),
                new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)));
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    @Test
    void postFormSendsUrlEncodedBodyAndParsesJson() {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("code", "a b&c");
        form.add("grant_type", "authorization_code");

        Map<String, Object> response = client.postForm(base + "/ok", form, "TikTok");

        assertThat(response).containsEntry("access_token", "t-1").containsEntry("n", 5);
        Recorded request = last.get();
        assertThat(request.method()).isEqualTo("POST");
        assertThat(request.contentType()).startsWith("application/x-www-form-urlencoded");
        assertThat(request.body()).isEqualTo("code=a+b%26c&grant_type=authorization_code");
        assertThat(request.authorization()).isNull();
    }

    @Test
    void postJsonSendsBearerAndJsonBody() {
        Map<String, Object> response = client.postJson(base + "/ok",
                Map.of("filters", Map.of("video_ids", java.util.List.of("1"))), "secret", "TikTok");

        assertThat(response).containsEntry("access_token", "t-1");
        Recorded request = last.get();
        assertThat(request.contentType()).startsWith("application/json");
        assertThat(request.authorization()).isEqualTo("Bearer secret");
        assertThat(request.body()).isEqualTo("{\"filters\":{\"video_ids\":[\"1\"]}}");
    }

    @Test
    void postJsonWithoutTokenSendsNoAuthorization() {
        client.postJson(base + "/ok", Map.of("a", 1), null, "TikTok");

        assertThat(last.get().authorization()).isNull();
    }

    @Test
    void getJsonPassesQueryAndOptionalBearer() {
        client.getJson(base + "/ok?fields=id,views", "tok", "YouTube");
        assertThat(last.get().method()).isEqualTo("GET");
        assertThat(last.get().query()).isEqualTo("fields=id,views");
        assertThat(last.get().authorization()).isEqualTo("Bearer tok");

        client.getJson(base + "/ok", "  ", "YouTube");
        assertThat(last.get().authorization()).isNull();
    }

    @Test
    void emptyJsonIsBadGatewayWithPlatformName() {
        assertThatThrownBy(() -> client.getJson(base + "/empty", null, "Instagram"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
                    assertThat(e.getReason()).isEqualTo("Instagram вернул пустой ответ, попробуйте позже");
                });
        assertThatThrownBy(() -> client.postForm(base + "/empty", new LinkedMultiValueMap<>(), "Instagram"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getReason()).contains("пустой ответ"));
        assertThatThrownBy(() -> client.postJson(base + "/empty", Map.of(), "t", "Instagram"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getReason()).contains("пустой ответ"));
    }

    @Test
    void serverErrorBecomesBadGateway() {
        assertThatThrownBy(() -> client.getJson(base + "/fail", null, "YouTube"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
                    assertThat(e.getReason()).isEqualTo("YouTube не отдал данные, попробуйте позже");
                });
        assertThatThrownBy(() -> client.postForm(base + "/fail", new LinkedMultiValueMap<>(), "TikTok"))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY);
                    assertThat(e.getReason()).isEqualTo("TikTok не ответил на запрос, попробуйте позже");
                });
        assertThatThrownBy(() -> client.postJson(base + "/fail", Map.of(), null, "TikTok"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getReason()).isEqualTo("TikTok не ответил на запрос, попробуйте позже"));
    }
}
