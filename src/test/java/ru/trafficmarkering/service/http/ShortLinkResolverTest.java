package ru.trafficmarkering.service.http;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;

import static org.assertj.core.api.Assertions.assertThat;

/** Разворачивание коротких ссылок HEAD-запросами против локальной заглушки */
class ShortLinkResolverTest {

    private final ShortLinkResolver resolver = new ShortLinkResolver();

    private HttpServer server;
    private String base;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        redirect("/short", 301, "/middle");
        redirect("/middle", 302, null); // абсолютный адрес — проставляется ниже
        server.createContext("/final", exchange -> exchange.sendResponseHeaders(200, -1));
        server.createContext("/gone", exchange -> exchange.sendResponseHeaders(404, -1));
        server.createContext("/no-location", exchange -> exchange.sendResponseHeaders(302, -1));
        server.createContext("/blank-location", exchange -> {
            exchange.getResponseHeaders().add("Location", " ");
            exchange.sendResponseHeaders(302, -1);
        });
        redirect("/loop1", 302, "/loop2");
        redirect("/loop2", 302, "/loop3");
        redirect("/loop3", 302, "/loop4");
        redirect("/loop4", 302, "/final");
        server.start();
        base = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private void redirect(String path, int status, String location) {
        server.createContext(path, exchange -> {
            String target = location != null ? location : base + "/final";
            exchange.getResponseHeaders().add("Location", target);
            exchange.sendResponseHeaders(status, -1);
        });
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    @Test
    void followsRelativeAndAbsoluteRedirectsToFinalPage() {
        assertThat(resolver.resolve(base + "/short")).isEqualTo(base + "/final");
    }

    @Test
    void nonRedirectKeepsUrl() {
        assertThat(resolver.resolve(base + "/final")).isEqualTo(base + "/final");
        assertThat(resolver.resolve(base + "/gone")).isEqualTo(base + "/gone");
    }

    @Test
    void redirectWithoutLocationStopsThere() {
        assertThat(resolver.resolve(base + "/no-location")).isEqualTo(base + "/no-location");
        assertThat(resolver.resolve(base + "/blank-location")).isEqualTo(base + "/blank-location");
    }

    @Test
    void stopsAfterThreeHops() {
        assertThat(resolver.resolve(base + "/loop1")).isEqualTo(base + "/loop4");
    }

    @Test
    void brokenUrlIsReturnedAsIs() {
        assertThat(resolver.resolve("not a url")).isEqualTo("not a url");
    }

    @Test
    void interruptedThreadReturnsCurrentUrlAndKeepsFlag() {
        Thread.currentThread().interrupt();
        try {
            assertThat(resolver.resolve(base + "/short")).isEqualTo(base + "/short");
            assertThat(Thread.currentThread().isInterrupted()).isTrue();
        } finally {
            Thread.interrupted();
        }
    }
}
