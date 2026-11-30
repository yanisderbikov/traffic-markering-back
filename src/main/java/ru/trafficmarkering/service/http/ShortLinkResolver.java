package ru.trafficmarkering.service.http;

import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.util.VideoUrls;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.function.LongSupplier;

/**
 * Разворачивает короткую или редирект-ссылку на ролик (vm.tiktok.com, instagram.com/share/…) до полной.
 * Ходит только по https, только на домены той площадки, с которой начиналась ссылка, и только на публичные
 * адреса: ссылку присылает креатор, и через открытый редирект на домене площадки он иначе заставил бы сервер
 * запросить любой адрес, в том числе внутреннюю сеть. Цепочка ушла с площадки — дальше не идём и отдаём
 * ссылку как есть, её отвергнет проверка ролика. Разворот идёт внутри транзакции расчёта и держит соединение
 * с БД, поэтому на всю цепочку отведено {@link #BUDGET}.
 */
@Component
@Log4j2
public class ShortLinkResolver {

    static final int MAX_HOPS = 3;
    static final Duration REQUEST_TIMEOUT = Duration.ofSeconds(3);
    /** Вся цепочка вместе с повторами GET; раньше худший случай доходил до 30 секунд */
    static final Duration BUDGET = Duration.ofSeconds(6);

    /** Один запрос без следования за редиректом: код ответа и заголовок Location. */
    interface Transport {
        Reply send(URI uri, String method, Duration timeout) throws IOException, InterruptedException;
    }

    record Reply(int status, String location) {
    }

    /** Адреса хоста; подменяется в тестах. */
    interface Lookup {
        InetAddress[] addresses(String host) throws UnknownHostException;
    }

    private final Transport transport;
    private final Lookup lookup;
    private final LongSupplier nanoTime;

    public ShortLinkResolver() {
        this(httpTransport(), InetAddress::getAllByName, System::nanoTime);
    }

    ShortLinkResolver(Transport transport, Lookup lookup, LongSupplier nanoTime) {
        this.transport = transport;
        this.lookup = lookup;
        this.nanoTime = nanoTime;
    }

    /**
     * Полная ссылка, куда ведёт короткая; если развернуть нельзя или не вышло — ссылка как есть.
     * Ссылку не площадки роликов не разворачивает вовсе.
     */
    public String resolve(String url) {
        if (url == null || url.isBlank()) {
            return url;
        }
        Platform platform = VideoUrls.detectPlatform(url);
        if (platform == null) {
            return url;
        }
        // Креаторы вставляют «vm.tiktok.com/…» без схемы: без неё запрос не собрать и ссылка не развернётся
        String current = url.contains("://") ? url : "https://" + url;
        long deadline = nanoTime.getAsLong() + BUDGET.toNanos();
        for (int hop = 0; hop < MAX_HOPS; hop++) {
            try {
                URI target = admit(platform, current);
                if (target == null) {
                    log.debug("Ссылку {} не запрашиваем: не https площадки {} или не публичный адрес", current,
                            platform);
                    return current;
                }
                String location = redirectOf(target, deadline);
                if (location == null) {
                    return current;
                }
                current = target.resolve(location).toString();
                if (VideoUrls.videoId(platform, current) != null) {
                    // Дошли до самого ролика: дальше ходить незачем
                    return current;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return current;
            } catch (Exception e) {
                log.debug("Короткая ссылка {} не развернулась: {}",
                        UrlSecrets.mask(current), UrlSecrets.mask(e.getMessage()));
                return current;
            }
        }
        return current;
    }

    /**
     * Адрес, который можно запросить: https (http поднимаем до https), домен исходной площадки, все адреса
     * хоста публичные. null — не запрашиваем.
     */
    URI admit(Platform platform, String url) throws UnknownHostException {
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException e) {
            return null;
        }
        String scheme = uri.getScheme() == null ? "" : uri.getScheme().toLowerCase();
        if (scheme.equals("http")) {
            uri = URI.create("https" + url.substring(url.indexOf(':')));
        } else if (!scheme.equals("https")) {
            return null;
        }
        if (uri.getHost() == null || uri.getRawUserInfo() != null
                || VideoUrls.detectPlatform(uri.toString()) != platform) {
            return null;
        }
        for (InetAddress address : lookup.addresses(uri.getHost())) {
            if (!publicAddress(address)) {
                return null;
            }
        }
        return uri;
    }

    /** Куда ведёт ссылка; null — не редирект. Часть площадок отвечает на HEAD ошибкой, а на GET редиректит. */
    private String redirectOf(URI uri, long deadline) throws IOException, InterruptedException {
        Reply reply = transport.send(uri, "HEAD", timeoutUntil(deadline));
        if (reply.status() >= 400) {
            reply = transport.send(uri, "GET", timeoutUntil(deadline));
        }
        if (reply.status() / 100 != 3) {
            return null;
        }
        String location = reply.location();
        return location == null || location.isBlank() ? null : location;
    }

    private Duration timeoutUntil(long deadline) throws IOException {
        long left = deadline - nanoTime.getAsLong();
        if (left <= 0) {
            throw new IOException("время на разворот ссылки вышло");
        }
        return Duration.ofNanos(Math.min(left, REQUEST_TIMEOUT.toNanos()));
    }

    /** Не локальный, не частный, не link-local и не служебный адрес: туда ходить можно. */
    static boolean publicAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
                || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        byte[] bytes = address.getAddress();
        int first = bytes[0] & 0xff;
        int second = bytes[1] & 0xff;
        if (bytes.length == 4) {
            return first != 0                                      // 0.0.0.0/8
                    && !(first == 100 && (second & 0xc0) == 64)    // 100.64.0.0/10, CGNAT
                    && !(first == 192 && second == 0 && (bytes[2] & 0xff) == 0) // 192.0.0.0/24
                    && !(first == 198 && (second & 0xfe) == 18)    // 198.18.0.0/15
                    && first < 240;                                // 240.0.0.0/4 и широковещательный
        }
        // fc00::/7 — уникальные локальные IPv6: на них живёт частная сеть Railway
        return (first & 0xfe) != 0xfc;
    }

    static Transport httpTransport() {
        HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NEVER)
                .connectTimeout(REQUEST_TIMEOUT)
                .build();
        return (uri, method, timeout) -> {
            HttpRequest request = HttpRequest.newBuilder(uri)
                    .method(method, HttpRequest.BodyPublishers.noBody())
                    .timeout(timeout)
                    .build();
            // Нужны только код и Location: тело (страница площадки на GET) не скачиваем, поток сразу закрываем
            HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());
            try (InputStream ignored = response.body()) {
                return new Reply(response.statusCode(), response.headers().firstValue("location").orElse(null));
            }
        };
    }
}
