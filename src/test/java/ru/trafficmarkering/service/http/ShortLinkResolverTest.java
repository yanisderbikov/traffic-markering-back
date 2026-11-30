package ru.trafficmarkering.service.http;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;

import static org.assertj.core.api.Assertions.assertThat;

class ShortLinkResolverTest {

    private HttpServer server;
    private String base;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        // Как TikTok с серверного IP: HEAD не пускает, GET отдаёт редирект на полный ролик
        server.createContext("/ZMhead-blocked", exchange -> {
            if ("HEAD".equals(exchange.getRequestMethod())) {
                exchange.sendResponseHeaders(405, -1);
            } else {
                exchange.getResponseHeaders().add("Location", "/@creator/video/7300000000000000000?_r=1");
                exchange.sendResponseHeaders(301, -1);
            }
            exchange.close();
        });
        server.createContext("/ZMplain", exchange -> {
            exchange.getResponseHeaders().add("Location", "/@creator/video/7300000000000000001");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/ZMdead", exchange -> {
            exchange.sendResponseHeaders(403, -1);
            exchange.close();
        });
        server.createContext("/@creator", exchange -> {
            exchange.sendResponseHeaders(200, -1);
            exchange.close();
        });
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void followsRedirectToFullLink() {
        assertThat(new ShortLinkResolver().resolve(base + "/ZMplain"))
                .isEqualTo(base + "/@creator/video/7300000000000000001");
    }

    @Test
    void fallsBackToGetWhenHeadIsRefused() {
        assertThat(new ShortLinkResolver().resolve(base + "/ZMhead-blocked"))
                .isEqualTo(base + "/@creator/video/7300000000000000000?_r=1");
    }

    @Test
    void returnsLinkAsIsWhenNothingRedirects() {
        assertThat(new ShortLinkResolver().resolve(base + "/ZMdead")).isEqualTo(base + "/ZMdead");
    }
}
