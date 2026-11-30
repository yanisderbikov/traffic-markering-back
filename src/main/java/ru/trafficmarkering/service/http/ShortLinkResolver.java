package ru.trafficmarkering.service.http;

import lombok.extern.log4j.Log4j2;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

@Component
@Log4j2
public class ShortLinkResolver {

    private static final int MAX_HOPS = 3;
    private static final Duration TIMEOUT = Duration.ofSeconds(5);

    private final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NEVER)
            .connectTimeout(TIMEOUT)
            .build();

    public String resolve(String url) {
        if (url == null || url.isBlank()) {
            return url;
        }
        // Креаторы вставляют «vm.tiktok.com/…» без схемы: без неё запрос не собрать и ссылка не развернётся
        String current = url.contains("://") ? url : "https://" + url;
        for (int hop = 0; hop < MAX_HOPS; hop++) {
            try {
                String location = redirectOf(current);
                if (location == null) {
                    return current;
                }
                current = URI.create(current).resolve(location).toString();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return current;
            } catch (Exception e) {
                log.debug("Короткая ссылка {} не развернулась: {}", current, e.getMessage());
                return current;
            }
        }
        return current;
    }

    /** Куда ведёт ссылка; null — не редирект. Часть площадок отвечает на HEAD ошибкой, а на GET редиректит. */
    private String redirectOf(String url) throws IOException, InterruptedException {
        HttpResponse<Void> response = send(url, "HEAD");
        if (response.statusCode() >= 400) {
            response = send(url, "GET");
        }
        if (response.statusCode() / 100 != 3) {
            return null;
        }
        String location = response.headers().firstValue("location").orElse(null);
        return location == null || location.isBlank() ? null : location;
    }

    private HttpResponse<Void> send(String url, String method) throws IOException, InterruptedException {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .method(method, HttpRequest.BodyPublishers.noBody())
                .timeout(TIMEOUT)
                .build();
        return client.send(request, HttpResponse.BodyHandlers.discarding());
    }
}
