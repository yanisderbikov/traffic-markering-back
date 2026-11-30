package ru.trafficmarkering.util;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.trafficmarkering.model.application.Platform;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class VideoUrlsTest {

    @Test
    void detectPlatform_byHost() {
        assertEquals(Platform.YOUTUBE_SHORTS, VideoUrls.detectPlatform("https://www.youtube.com/shorts/dQw4w9WgXcQ"));
        assertEquals(Platform.YOUTUBE_SHORTS, VideoUrls.detectPlatform("https://youtu.be/dQw4w9WgXcQ"));
        assertEquals(Platform.YOUTUBE_SHORTS, VideoUrls.detectPlatform("m.youtube.com/watch?v=dQw4w9WgXcQ"));
        assertEquals(Platform.TIKTOK, VideoUrls.detectPlatform("https://www.tiktok.com/@creator/video/7300000000000000000"));
        assertEquals(Platform.TIKTOK, VideoUrls.detectPlatform("https://vm.tiktok.com/ZMabcdefg/"));
        assertEquals(Platform.INSTAGRAM, VideoUrls.detectPlatform("https://www.instagram.com/reel/ABC123/"));
    }

    @Test
    void detectPlatform_unknownOrLookalikeHost() {
        assertNull(VideoUrls.detectPlatform("https://t.me/channel/123"));
        assertNull(VideoUrls.detectPlatform("https://notyoutube.com/shorts/dQw4w9WgXcQ"));
        assertNull(VideoUrls.detectPlatform("just text"));
        assertNull(VideoUrls.detectPlatform(null));
    }

    @Test
    void youtubeVideoId_shorts() {
        assertEquals("dQw4w9WgXcQ", VideoUrls.youtubeVideoId("https://www.youtube.com/shorts/dQw4w9WgXcQ"));
    }

    @Test
    void youtubeVideoId_watchWithExtraParams() {
        assertEquals("dQw4w9WgXcQ",
                VideoUrls.youtubeVideoId("https://www.youtube.com/watch?t=10&v=dQw4w9WgXcQ&feature=share"));
    }

    @Test
    void youtubeVideoId_shortHost() {
        assertEquals("dQw4w9WgXcQ", VideoUrls.youtubeVideoId("https://youtu.be/dQw4w9WgXcQ?si=abc"));
    }

    @Test
    void youtubeVideoId_unknownLink() {
        assertNull(VideoUrls.youtubeVideoId("https://www.tiktok.com/@user/video/7300000000000000000"));
        assertNull(VideoUrls.youtubeVideoId(null));
    }

    @Test
    void tiktokVideoId_fromProfileLink() {
        assertEquals("7300000000000000000",
                VideoUrls.tiktokVideoId("https://www.tiktok.com/@creator/video/7300000000000000000?is_from_webapp=1"));
    }

    @Test
    void tiktokVideoId_shortLinkNotResolvable() {
        assertNull(VideoUrls.tiktokVideoId("https://vm.tiktok.com/ZMabcdefg/"));
    }

    @Test
    void canonical_dropsQueryWwwAndTrailingSlash() {
        assertEquals("instagram.com/reel/ABC123",
                VideoUrls.canonical("https://www.instagram.com/reel/ABC123/?igsh=xyz"));
        assertEquals("instagram.com/reel/ABC123",
                VideoUrls.canonical("https://instagram.com/reel/ABC123"));
    }

    @Test
    void canonical_handlesGarbage() {
        assertNull(VideoUrls.canonical(null));
        assertNull(VideoUrls.canonical("   "));
    }

    @Test
    void videoKey_sameYoutubeVideoInDifferentLinkForms() {
        String fromShorts = VideoUrls.videoKey(Platform.YOUTUBE_SHORTS,
                "https://www.youtube.com/shorts/dQw4w9WgXcQ");
        String fromWatch = VideoUrls.videoKey(Platform.YOUTUBE_SHORTS,
                "https://youtube.com/watch?v=dQw4w9WgXcQ&feature=share");
        String fromShortHost = VideoUrls.videoKey(Platform.YOUTUBE_SHORTS,
                "https://youtu.be/dQw4w9WgXcQ?si=abc");
        assertEquals("YOUTUBE_SHORTS:dQw4w9WgXcQ", fromShorts);
        assertEquals(fromShorts, fromWatch);
        assertEquals(fromShorts, fromShortHost);
    }

    @Test
    void videoKey_sameTiktokVideoWithDifferentTracking() {
        String plain = VideoUrls.videoKey(Platform.TIKTOK,
                "https://www.tiktok.com/@creator/video/7300000000000000000");
        String tracked = VideoUrls.videoKey(Platform.TIKTOK,
                "https://www.tiktok.com/@creator/video/7300000000000000000?is_from_webapp=1&sender_device=pc");
        assertEquals("TIKTOK:7300000000000000000", plain);
        assertEquals(plain, tracked);
    }

    @Test
    void videoKey_sameInstagramReelWithDifferentDecoration() {
        String plain = VideoUrls.videoKey(Platform.INSTAGRAM, "https://instagram.com/reel/ABC123");
        String decorated = VideoUrls.videoKey(Platform.INSTAGRAM,
                "https://www.instagram.com/reel/ABC123/?igsh=MzRlODBiNWFlZA==");
        assertEquals("INSTAGRAM:ABC123", plain);
        assertEquals(plain, decorated);
    }

    /** Один и тот же пост Instagram открывается по любой из этих ссылок — ключ у всех один. */
    @ParameterizedTest
    @ValueSource(strings = {
            "https://www.instagram.com/reel/C8ab_c-1Xyz/",
            "https://instagram.com/reel/C8ab_c-1Xyz",
            "instagram.com/reel/C8ab_c-1Xyz",
            "https://www.instagram.com/reel/C8ab_c-1Xyz/?igsh=MzRlODBiNWFlZA==",
            "https://www.instagram.com/reel/C8ab_c-1Xyz?utm_source=ig_web_copy_link#comments",
            "https://www.instagram.com/reels/C8ab_c-1Xyz/",
            "https://www.instagram.com/p/C8ab_c-1Xyz/",
            "https://instagram.com/p/C8ab_c-1Xyz",
            "https://www.instagram.com/tv/C8ab_c-1Xyz/",
            "https://www.instagram.com/creator.name_1/reel/C8ab_c-1Xyz/",
            "https://www.instagram.com/creator/p/C8ab_c-1Xyz/?img_index=1",
            "https://m.instagram.com/reel/C8ab_c-1Xyz/",
            "https://instagr.am/p/C8ab_c-1Xyz/",
            "HTTPS://WWW.INSTAGRAM.COM/reel/C8ab_c-1Xyz/"
    })
    void videoKey_instagramShortcodeFromEveryLinkForm(String url) {
        assertEquals("INSTAGRAM:C8ab_c-1Xyz", VideoUrls.videoKey(Platform.INSTAGRAM, url));
    }

    @Test
    void videoKey_instagramShortcodeIsCaseSensitive() {
        assertNotEquals(
                VideoUrls.videoKey(Platform.INSTAGRAM, "https://www.instagram.com/reel/ABC123/"),
                VideoUrls.videoKey(Platform.INSTAGRAM, "https://www.instagram.com/reel/abc123/"));
    }

    /** Профиль, поиск, сторис и share-редирект — не ссылка на пост: ключа нет, ссылку сначала разворачивают. */
    @ParameterizedTest
    @ValueSource(strings = {
            "https://www.instagram.com/creator/",
            "https://www.instagram.com/",
            "https://www.instagram.com/explore/tags/vpn/",
            "https://www.instagram.com/stories/creator/3300000000000000000/",
            "https://www.instagram.com/share/reel/BAxyz12345/",
            "https://www.instagram.com/share/p/BAxyz12345",
            "https://www.instagram.com/reel/",
            "https://www.instagram.com/reel/abc/"
    })
    void videoKey_instagramLinkWithoutPostHasNoKey(String url) {
        assertNull(VideoUrls.instagramShortcode(url));
        assertNull(VideoUrls.videoKey(Platform.INSTAGRAM, url));
    }

    @Test
    void videoKey_tiktokShortLinkHasNoKeyUntilResolved() {
        assertNull(VideoUrls.videoKey(Platform.TIKTOK, "https://vm.tiktok.com/ZMabcdefg/"));
        assertNull(VideoUrls.videoKey(Platform.TIKTOK, "https://www.tiktok.com/t/ZTRabcdef/"));
        assertEquals("TIKTOK:7300000000000000000", VideoUrls.videoKey(Platform.TIKTOK,
                "https://www.tiktok.com/@creator/video/7300000000000000000?_r=1&_t=ZM-8"));
    }

    @Test
    void videoKey_youtubeLinkWithoutVideoHasNoKey() {
        assertNull(VideoUrls.videoKey(Platform.YOUTUBE_SHORTS, "https://www.youtube.com/@creator"));
    }

    @Test
    void videoKey_differentVideosDoNotCollide() {
        assertNotEquals(
                VideoUrls.videoKey(Platform.TIKTOK, "https://www.tiktok.com/@a/video/7300000000000000000"),
                VideoUrls.videoKey(Platform.TIKTOK, "https://www.tiktok.com/@a/video/7300000000000000001"));
    }

    @Test
    void videoKey_samePathOnDifferentPlatformsDoesNotCollide() {
        assertNotEquals(
                VideoUrls.videoKey(Platform.INSTAGRAM, "https://instagram.com/reel/ABC123"),
                VideoUrls.videoKey(Platform.TELEGRAM, "https://instagram.com/reel/ABC123"));
    }
}
