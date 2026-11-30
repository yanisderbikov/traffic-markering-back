package ru.trafficmarkering.service.http;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;

class ShortLinkResolverTest {

    private HttpServer server;
    private final List<String> requested = new ArrayList<>();
    private final List<Duration> timeouts = new ArrayList<>();
    private final AtomicLong clock = new AtomicLong();
    private final ShortLinkResolver.Lookup publicDns = host -> new InetAddress[]{InetAddress.getByName("157.240.1.1")};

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
            exchange.getResponseHeaders().add("Location", "https://www.tiktok.com/@creator/video/7300000000000000001");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/ZMdead", exchange -> {
            exchange.sendResponseHeaders(403, -1);
            exchange.close();
        });
        // Открытый редирект на домене площадки уводит во внутреннюю сеть
        server.createContext("/ZMmetadata", exchange -> {
            exchange.getResponseHeaders().add("Location", "http://169.254.169.254/latest/meta-data/");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.createContext("/ZMoff", exchange -> {
            exchange.getResponseHeaders().add("Location", "https://evil.example/@creator/video/7300000000000000002");
            exchange.sendResponseHeaders(302, -1);
            exchange.close();
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        server.stop(0);
    }

    /** Настоящий HTTP до локального сервера, но адреса площадки и проверка адресов — как в бою. */
    private ShortLinkResolver resolver() {
        ShortLinkResolver.Transport http = ShortLinkResolver.httpTransport();
        String local = "http://127.0.0.1:" + server.getAddress().getPort();
        return new ShortLinkResolver((uri, method, timeout) -> {
            requested.add(method + " " + uri);
            timeouts.add(timeout);
            return http.send(URI.create(local + uri.getRawPath()), method, timeout);
        }, publicDns, clock::get);
    }

    @Test
    void followsRedirectToFullLinkAndStopsAtVideo() {
        assertThat(resolver().resolve("https://vm.tiktok.com/ZMplain"))
                .isEqualTo("https://www.tiktok.com/@creator/video/7300000000000000001");
        assertThat(requested).containsExactly("HEAD https://vm.tiktok.com/ZMplain");
    }

    @Test
    void fallsBackToGetWhenHeadIsRefused() {
        assertThat(resolver().resolve("vm.tiktok.com/ZMhead-blocked"))
                .isEqualTo("https://vm.tiktok.com/@creator/video/7300000000000000000?_r=1");
        assertThat(requested).containsExactly("HEAD https://vm.tiktok.com/ZMhead-blocked",
                "GET https://vm.tiktok.com/ZMhead-blocked");
    }

    @Test
    void returnsLinkAsIsWhenNothingRedirects() {
        assertThat(resolver().resolve("https://vm.tiktok.com/ZMdead")).isEqualTo("https://vm.tiktok.com/ZMdead");
    }

    @Test
    void upgradesHttpToHttps() {
        resolver().resolve("http://vm.tiktok.com/ZMplain");

        assertThat(requested).containsExactly("HEAD https://vm.tiktok.com/ZMplain");
    }

    @Test
    void doesNotFollowRedirectIntoPrivateNetwork() {
        assertThat(resolver().resolve("https://vm.tiktok.com/ZMmetadata"))
                .isEqualTo("http://169.254.169.254/latest/meta-data/");
        assertThat(requested).containsExactly("HEAD https://vm.tiktok.com/ZMmetadata");
    }

    @Test
    void doesNotFollowRedirectOffPlatform() {
        assertThat(resolver().resolve("https://vm.tiktok.com/ZMoff"))
                .isEqualTo("https://evil.example/@creator/video/7300000000000000002");
        assertThat(requested).hasSize(1);
    }

    @Test
    void doesNotRequestForeignHostsOrPrivateAddressesAtAll() {
        assertThat(resolver().resolve("https://evil.example/ZMplain")).isEqualTo("https://evil.example/ZMplain");
        assertThat(resolver().resolve("ftp://vm.tiktok.com/ZMplain")).isEqualTo("ftp://vm.tiktok.com/ZMplain");
        assertThat(resolver().resolve("https://tiktok.com@evil.example/ZMplain"))
                .isEqualTo("https://tiktok.com@evil.example/ZMplain");

        ShortLinkResolver internalDns = new ShortLinkResolver((uri, method, timeout) -> {
            requested.add(method + " " + uri);
            return new ShortLinkResolver.Reply(302, "https://www.tiktok.com/@a/video/7300000000000000003");
        }, host -> new InetAddress[]{InetAddress.getByName("10.0.0.5")}, clock::get);
        assertThat(internalDns.resolve("https://vm.tiktok.com/ZMplain")).isEqualTo("https://vm.tiktok.com/ZMplain");

        assertThat(requested).isEmpty();
    }

    @Test
    void wholeChainFitsInBudget() {
        // Каждый запрос «висит» 4 секунды и редиректит дальше по площадке без id ролика
        ShortLinkResolver slow = new ShortLinkResolver((uri, method, timeout) -> {
            requested.add(method + " " + uri);
            timeouts.add(timeout);
            clock.addAndGet(Duration.ofSeconds(4).toNanos());
            return new ShortLinkResolver.Reply(302, "/next" + requested.size());
        }, publicDns, clock::get);

        assertThat(slow.resolve("https://vm.tiktok.com/ZMslow")).isEqualTo("https://vm.tiktok.com/next2");

        assertThat(requested).hasSize(2);
        assertThat(timeouts).containsExactly(ShortLinkResolver.REQUEST_TIMEOUT, Duration.ofSeconds(2));
    }

    @Test
    void publicAddress_rejectsLocalPrivateAndLinkLocal() throws IOException {
        for (String address : List.of("127.0.0.1", "10.1.2.3", "172.16.0.1", "192.168.1.1", "169.254.169.254",
                "100.64.0.1", "0.0.0.0", "198.18.0.1", "255.255.255.255", "::1", "fe80::1", "fd12:3456::1")) {
            assertThat(ShortLinkResolver.publicAddress(InetAddress.getByName(address))).as(address).isFalse();
        }
        for (String address : List.of("157.240.1.1", "8.8.8.8", "2a03:2880:f12f::1")) {
            assertThat(ShortLinkResolver.publicAddress(InetAddress.getByName(address))).as(address).isTrue();
        }
    }
}
