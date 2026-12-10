package ru.trafficmarkering.service.social;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.social.SocialLinkMethod;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SocialPlatformsTest {

    @Test
    void slugsMapToPlatformsCaseInsensitive() {
        assertThat(SocialPlatforms.require("tiktok")).isEqualTo(Platform.TIKTOK);
        assertThat(SocialPlatforms.require("Instagram")).isEqualTo(Platform.INSTAGRAM);
        assertThat(SocialPlatforms.require("YOUTUBE")).isEqualTo(Platform.YOUTUBE_SHORTS);
    }

    @Test
    void unknownOrMissingSlugIsNotFound() {
        for (String slug : new String[]{"vk", "youtube_shorts", null}) {
            assertThatThrownBy(() -> SocialPlatforms.require(slug))
                    .isInstanceOfSatisfying(ResponseStatusException.class,
                            e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        }
    }

    @Test
    void integrationFlagSelectsLinkMethod() {
        assertThat(new SocialIntegration(true).linkMethod()).isEqualTo(SocialLinkMethod.SCRAPE);
        assertThat(new SocialIntegration(false).linkMethod()).isEqualTo(SocialLinkMethod.OAUTH);
        assertThat(new SocialIntegration(false).scrape()).isFalse();
    }
}
