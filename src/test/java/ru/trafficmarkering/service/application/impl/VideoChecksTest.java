package ru.trafficmarkering.service.application.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.ApplicationStatus;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.service.http.ShortLinkResolver;
import ru.trafficmarkering.service.social.SocialVideoOwnership;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class VideoChecksTest {

    private final GetterApplication getterApplication = mock(GetterApplication.class);
    private final GetterSocialAccount getterSocialAccount = mock(GetterSocialAccount.class);
    private final ShortLinkResolver shortLinkResolver = mock(ShortLinkResolver.class);
    private final SocialVideoOwnership socialVideoOwnership = mock(SocialVideoOwnership.class);

    private final VideoChecks checks = new VideoChecks(getterApplication, getterSocialAccount, shortLinkResolver,
            socialVideoOwnership);

    private final User creator = User.builder().id(2L).name("Креатор").role(Role.CREATOR).build();

    private Campaign campaign;

    @BeforeEach
    void setUp() {
        campaign = Campaign.builder()
                .id(UUID.randomUUID())
                .title("VPN")
                .platforms(Set.of(Platform.INSTAGRAM, Platform.TIKTOK, Platform.YOUTUBE_SHORTS))
                .build();
        when(getterSocialAccount.getActiveByUserIdAndPlatform(any(), any()))
                .thenReturn(Optional.of(new SocialAccount()));
        when(getterApplication.getActiveByVideoKey(anyString())).thenReturn(Optional.empty());
    }

    @Test
    void instagram_postLinkVariantOfAlreadySubmittedReel_isConflict() {
        Application earlier = Application.builder()
                .id(UUID.randomUUID())
                .campaign(Campaign.builder().id(UUID.randomUUID()).title("Другое объявление").build())
                .creator(creator)
                .status(ApplicationStatus.PENDING)
                .build();
        when(getterApplication.getActiveByVideoKey("INSTAGRAM:C8abcDEF12")).thenReturn(Optional.of(earlier));

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> checks.attach(newWork(), campaign, creator, "https://www.instagram.com/p/C8abcDEF12/"));

        assertEquals(HttpStatus.CONFLICT, error.getStatusCode());
        assertThat(error.getReason()).contains("Другое объявление");
        verify(socialVideoOwnership, never()).requireOwnedBy(any(), any(), any());
    }

    @Test
    void instagram_reelLinkIsKeyedByShortcodeWithoutResolving() {
        Application work = newWork();

        checks.attach(work, campaign, creator, "https://www.instagram.com/creator/reel/C8abcDEF12/?igsh=xyz");

        assertEquals(Platform.INSTAGRAM, work.getPlatform());
        assertEquals("INSTAGRAM:C8abcDEF12", work.getVideoKey());
        verifyNoInteractions(shortLinkResolver);
        verify(socialVideoOwnership).requireOwnedBy(creator, Platform.INSTAGRAM,
                "https://www.instagram.com/creator/reel/C8abcDEF12/?igsh=xyz");
    }

    @Test
    void instagram_shareLinkIsResolvedToPost() {
        String share = "https://www.instagram.com/share/reel/BAxyz12345/";
        when(shortLinkResolver.resolve(share)).thenReturn("https://www.instagram.com/reel/C8abcDEF12/");
        Application work = newWork();

        checks.attach(work, campaign, creator, share);

        assertEquals("INSTAGRAM:C8abcDEF12", work.getVideoKey());
        assertEquals("https://www.instagram.com/reel/C8abcDEF12/", work.getVideoUrl());
    }

    @Test
    void instagram_profileLinkIsRejected() {
        String profile = "https://www.instagram.com/creator/";
        when(shortLinkResolver.resolve(profile)).thenReturn(profile);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> checks.attach(newWork(), campaign, creator, profile));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        assertThat(error.getReason()).contains("instagram.com/reel/");
        verify(getterApplication, never()).getActiveByVideoKey(any());
    }

    @Test
    void tiktok_shortLinkKeyIsTakenFromResolvedVideoId() {
        String shortLink = "https://vm.tiktok.com/ZMabcdefg/";
        String full = "https://www.tiktok.com/@creator/video/7300000000000000000?_r=1";
        when(shortLinkResolver.resolve(shortLink)).thenReturn(full);
        Application work = newWork();

        checks.attach(work, campaign, creator, shortLink);

        assertEquals("TIKTOK:7300000000000000000", work.getVideoKey());
        assertEquals(full, work.getVideoUrl());
        verify(socialVideoOwnership).requireOwnedBy(creator, Platform.TIKTOK, full);
    }

    @Test
    void tiktok_unresolvedShortLinkAsksForFullLink() {
        String shortLink = "https://vm.tiktok.com/ZMabcdefg/";
        when(shortLinkResolver.resolve(shortLink)).thenReturn(shortLink);

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> checks.attach(newWork(), campaign, creator, shortLink));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        assertThat(error.getReason()).contains("полную ссылку").contains("tiktok.com/@ник/video/");
        verify(getterApplication, never()).getActiveByVideoKey(any());
        verify(socialVideoOwnership, never()).requireOwnedBy(any(), any(), any());
    }

    @Test
    void shortLinkRedirectingToAnotherPlatformIsRejected() {
        String shortLink = "https://vm.tiktok.com/ZMabcdefg/";
        when(shortLinkResolver.resolve(shortLink)).thenReturn("https://evil.example/video/7300000000000000000");

        ResponseStatusException error = assertThrows(ResponseStatusException.class,
                () -> checks.attach(newWork(), campaign, creator, shortLink));

        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
    }

    @Test
    void identify_doesNotTouchPaidChecks() {
        VideoChecks.Video video = checks.identify("https://instagram.com/reels/C8abcDEF12");

        assertEquals(new VideoChecks.Video(Platform.INSTAGRAM, "https://instagram.com/reels/C8abcDEF12",
                "INSTAGRAM:C8abcDEF12"), video);
        verifyNoInteractions(socialVideoOwnership, getterApplication);
    }

    private Application newWork() {
        return Application.builder()
                .id(UUID.randomUUID())
                .campaign(campaign)
                .creator(creator)
                .status(ApplicationStatus.IN_PROGRESS)
                .build();
    }
}
