package ru.trafficmarkering.service.http;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class UrlSecretsTest {

    @Test
    void masksInstagramTokenExchange() {
        String url = "https://graph.instagram.com/access_token?grant_type=ig_exchange_token"
                + "&client_secret=S3CR3T&access_token=IGQVJtoken123";

        assertThat(UrlSecrets.mask(url)).isEqualTo("https://graph.instagram.com/access_token"
                + "?grant_type=ig_exchange_token&client_secret=***&access_token=***");
    }

    @Test
    void masksYoutubeKeyAndKeepsOtherParameters() {
        String url = "https://www.googleapis.com/youtube/v3/videos?part=statistics&id=Y2Ah_DFr8cw&key=AIzaSyKEY";

        assertThat(UrlSecrets.mask(url))
                .isEqualTo("https://www.googleapis.com/youtube/v3/videos?part=statistics&id=Y2Ah_DFr8cw&key=***");
    }

    @Test
    void masksRefreshTokenCodeAndFirstParameter() {
        assertThat(UrlSecrets.mask("https://x.test/cb?code=AQB1&state=abc"))
                .isEqualTo("https://x.test/cb?code=***&state=abc");
        assertThat(UrlSecrets.mask("https://x.test/refresh?refresh_token=r1#frag"))
                .isEqualTo("https://x.test/refresh?refresh_token=***#frag");
        assertThat(UrlSecrets.mask("https://x.test/a?ACCESS_TOKEN=T&limit=100"))
                .isEqualTo("https://x.test/a?ACCESS_TOKEN=***&limit=100");
    }

    /** Так выглядит сообщение таймаута RestClient: адрес в кавычках внутри текста. */
    @Test
    void masksUrlInsideExceptionMessage() {
        String message = "I/O error on GET request for \"https://graph.instagram.com/v21.0/me/media"
                + "?fields=id&access_token=IGQVJtoken123\": Read timed out";

        assertThat(UrlSecrets.mask(message)).isEqualTo("I/O error on GET request for "
                + "\"https://graph.instagram.com/v21.0/me/media?fields=id&access_token=***\": Read timed out");
    }

    @Test
    void masksJsonFieldsAndBotToken() {
        assertThat(UrlSecrets.mask("{\"access_token\": \"IGQV\", \"token_type\":\"bearer\", \"code\": 190}"))
                .isEqualTo("{\"access_token\": \"***\", \"token_type\":\"bearer\", \"code\": 190}");
        assertThat(UrlSecrets.mask("https://api.telegram.org/bot123456:AAH-x_y/getMe"))
                .isEqualTo("https://api.telegram.org/bot***/getMe");
    }

    @Test
    void leavesTextWithoutSecretsAsIs() {
        assertThat(UrlSecrets.mask(null)).isNull();
        assertThat(UrlSecrets.mask("")).isEmpty();
        assertThat(UrlSecrets.mask("https://www.tiktok.com/@a/video/1?is_from_webapp=1&lang=ru"))
                .isEqualTo("https://www.tiktok.com/@a/video/1?is_from_webapp=1&lang=ru");
    }
}
