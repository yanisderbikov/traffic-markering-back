package ru.trafficmarkering.service.http;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Секреты из query (токен креатора, client_secret, key) не должны попадать в лог ни в адресе, ни в стектрейсе. */
class JsonHttpClientTest {

    private static final String TOKEN = "IGQVJcreatorToken123";
    private static final String CLIENT_SECRET = "appSecret456";

    private final JsonHttpClient client = new JsonHttpClient();
    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger(JsonHttpClient.class);
    private HttpServer server;

    @BeforeEach
    void setUp() throws IOException {
        appender.start();
        logger.addAppender(appender);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = ("{\"error\":{\"message\":\"Invalid OAuth access token\",\"type\":\"OAuthException\","
                    + "\"code\":190}}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(400, bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
        logger.detachAppender(appender);
    }

    @Test
    void errorResponseIsLoggedWithMaskedUrlAndBody() {
        String url = "http://127.0.0.1:" + server.getAddress().getPort()
                + "/access_token?grant_type=ig_exchange_token&client_secret=" + CLIENT_SECRET
                + "&access_token=" + TOKEN;

        assertThatThrownBy(() -> client.getJson(url, null, "Instagram"))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_GATEWAY));

        ILoggingEvent event = singleEvent();
        assertThat(event.getFormattedMessage())
                .contains("client_secret=***", "access_token=***", "HTTP 400", "Invalid OAuth access token")
                .doesNotContain(TOKEN, CLIENT_SECRET);
        assertThat(event.getThrowableProxy()).isNull();
    }

    /** У таймаута и отказа соединения адрес целиком сидит в сообщении исключения. */
    @Test
    void connectionFailureIsLoggedWithoutSecretsAndStacktrace() throws IOException {
        int closedPort;
        try (ServerSocket socket = new ServerSocket(0)) {
            closedPort = socket.getLocalPort();
        }
        String url = "http://127.0.0.1:" + closedPort + "/v21.0/me/media?fields=id&access_token=" + TOKEN;

        assertThatThrownBy(() -> client.getJson(url, null, "Instagram"))
                .isInstanceOf(ResponseStatusException.class);

        ILoggingEvent event = singleEvent();
        assertThat(event.getFormattedMessage())
                .contains("access_token=***", "ResourceAccessException")
                .doesNotContain(TOKEN);
        assertThat(event.getThrowableProxy()).isNull();
    }

    private ILoggingEvent singleEvent() {
        assertThat(appender.list).hasSize(1);
        return appender.list.get(0);
    }
}
