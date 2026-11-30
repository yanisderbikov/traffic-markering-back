package ru.trafficmarkering.util;

import ru.trafficmarkering.model.application.Platform;

import java.net.URI;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class VideoUrls {

    private static final Pattern YOUTUBE_PATH = Pattern.compile(
            "/(?:shorts|embed|live|v)/([A-Za-z0-9_-]{6,64})");
    private static final Pattern YOUTUBE_WATCH = Pattern.compile(
            "[?&]v=([A-Za-z0-9_-]{6,64})");
    private static final Pattern YOUTUBE_SHORT_HOST = Pattern.compile(
            "^/([A-Za-z0-9_-]{6,64})");
    private static final Pattern TIKTOK_VIDEO = Pattern.compile(
            "/video/(\\d{6,32})");
    /**
     * Shortcode поста Instagram: /p/, /reel/, /reels/, /tv/, в том числе после ника (/ник/reel/…).
     * /share/… — ссылка-редирект с другим кодом, /stories/… — не пост: их сначала разворачиваем.
     * Тот же шаблон стоит в миграции V42_2, поэтому применяем его к строке ссылки целиком, а не к URI.
     */
    private static final Pattern INSTAGRAM_SHORTCODE = Pattern.compile(
            "^(?:[A-Za-z][A-Za-z0-9+.-]*://)?[^/?#]+/(?!share/|stories/)(?:[A-Za-z0-9._]+/)?"
                    + "(?:p|reels?|tv)/([A-Za-z0-9_-]{5,64})(?:[/?#]|$)");

    private VideoUrls() {
    }

    public static Platform detectPlatform(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        URI uri = parse(url.trim());
        if (uri == null || uri.getHost() == null) {
            return null;
        }
        String host = uri.getHost().toLowerCase();
        if (hostMatches(host, "youtube.com") || hostMatches(host, "youtu.be")) {
            return Platform.YOUTUBE_SHORTS;
        }
        if (hostMatches(host, "tiktok.com")) {
            return Platform.TIKTOK;
        }
        if (hostMatches(host, "instagram.com") || hostMatches(host, "instagr.am")) {
            return Platform.INSTAGRAM;
        }
        return null;
    }

    private static boolean hostMatches(String host, String domain) {
        return host.equals(domain) || host.endsWith("." + domain);
    }

    /**
     * Ключ ролика для защиты от повторной подачи. У площадок с роликами — только id ролика: любая форма ссылки
     * на один ролик даёт один ключ. Id из ссылки не достать — null, такую ссылку принимать нельзя.
     */
    public static String videoKey(Platform platform, String url) {
        if (platform == null || url == null || url.isBlank()) {
            return null;
        }
        if (Platform.acceptingVideos().contains(platform)) {
            String id = videoId(platform, url);
            return id != null ? platform.name() + ":" + id : null;
        }
        String identifier = canonical(url);
        if (identifier == null) {
            identifier = url.trim().toLowerCase();
        }
        return platform.name() + ":" + identifier;
    }

    /** Id ролика на площадке: YouTube и TikTok — id видео, Instagram — shortcode (регистр значим). */
    public static String videoId(Platform platform, String url) {
        if (platform == null) {
            return null;
        }
        return switch (platform) {
            case YOUTUBE_SHORTS -> youtubeVideoId(url);
            case TIKTOK -> tiktokVideoId(url);
            case INSTAGRAM -> instagramShortcode(url);
            default -> null;
        };
    }

    public static String instagramShortcode(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        Matcher matcher = INSTAGRAM_SHORTCODE.matcher(url.trim());
        return matcher.find() ? matcher.group(1) : null;
    }

    public static String youtubeVideoId(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        String trimmed = url.trim();
        Matcher path = YOUTUBE_PATH.matcher(trimmed);
        if (path.find()) {
            return path.group(1);
        }
        Matcher watch = YOUTUBE_WATCH.matcher(trimmed);
        if (watch.find()) {
            return watch.group(1);
        }
        URI uri = parse(trimmed);
        if (uri != null && uri.getHost() != null && uri.getHost().endsWith("youtu.be")) {
            Matcher shortHost = YOUTUBE_SHORT_HOST.matcher(uri.getPath() == null ? "" : uri.getPath());
            if (shortHost.find()) {
                return shortHost.group(1);
            }
        }
        return null;
    }

    public static String tiktokVideoId(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        Matcher matcher = TIKTOK_VIDEO.matcher(url.trim());
        return matcher.find() ? matcher.group(1) : null;
    }

    public static String canonical(String url) {
        if (url == null || url.isBlank()) {
            return null;
        }
        URI uri = parse(url.trim());
        if (uri == null || uri.getHost() == null) {
            return null;
        }
        String host = uri.getHost().toLowerCase();
        if (host.startsWith("www.")) {
            host = host.substring(4);
        }
        String path = uri.getPath() == null ? "" : uri.getPath();
        while (path.endsWith("/")) {
            path = path.substring(0, path.length() - 1);
        }
        return host + path;
    }

    private static URI parse(String url) {
        try {
            return URI.create(url.contains("://") ? url : "https://" + url);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
