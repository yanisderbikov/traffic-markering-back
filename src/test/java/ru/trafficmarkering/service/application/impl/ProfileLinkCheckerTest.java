package ru.trafficmarkering.service.application.impl;

import org.junit.jupiter.api.Test;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.PlacementCheck;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.service.scrape.ProfileRef;
import ru.trafficmarkering.service.scrape.ScrapeCreatorsApi;
import ru.trafficmarkering.service.scrape.ScrapeCreatorsException;
import ru.trafficmarkering.service.scrape.ScrapeProfile;
import ru.trafficmarkering.service.social.SocialIntegration;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Автопроверка рекламной ссылки в профиле креатора: что считаем «нашли», «нет» и «не удалось проверить» */
class ProfileLinkCheckerTest {

    private static final String PROMO = "https://promo.example.com/offer";
    private static final String CHANNEL_ID = "UC1234567890abcdefghijAB";

    private final ScrapeCreatorsApi api = mock(ScrapeCreatorsApi.class);
    private final GetterSocialAccount accounts = mock(GetterSocialAccount.class);
    private final User creator = User.builder().id(7L).name("Креатор").role(Role.CREATOR).build();

    private ProfileLinkChecker checker(boolean scrape) {
        return new ProfileLinkChecker(new SocialIntegration(scrape), api, accounts);
    }

    private Application application(String promoUrl, Platform platform) {
        Campaign campaign = Campaign.builder().title("Оффер").promoUrl(promoUrl).build();
        return Application.builder().campaign(campaign).creator(creator).platform(platform).build();
    }

    private SocialAccount account(String username, String externalId) {
        return SocialAccount.builder().user(creator).username(username).externalId(externalId).build();
    }

    private static ScrapeProfile profileWith(List<String> links) {
        return new ScrapeProfile("id", "anya", "Аня", null, 100L, null, ScrapeProfile.Privacy.PUBLIC, links);
    }

    @Test
    void nothingToCompareIsUnknown() {
        Application noPromo = application(null, Platform.TIKTOK);
        assertThat(checker(true).check(noPromo)).isEqualTo(PlacementCheck.UNKNOWN);
        assertThat(noPromo.link().getCheckDetail()).isEqualTo("Нет ролика или рекламной ссылки для сравнения");
        assertThat(noPromo.link().getCheckedAt()).isNotNull();

        assertThat(checker(true).check(application(PROMO, null))).isEqualTo(PlacementCheck.UNKNOWN);
    }

    @Test
    void withoutScrapeCreatorsModeratorChecksByScreenshot() {
        Application off = application(PROMO, Platform.TIKTOK);
        assertThat(checker(false).check(off)).isEqualTo(PlacementCheck.UNKNOWN);
        assertThat(off.link().getCheckDetail()).contains("не подключена");

        when(api.isConfigured()).thenReturn(false);
        assertThat(checker(true).check(application(PROMO, Platform.TIKTOK))).isEqualTo(PlacementCheck.UNKNOWN);
        verify(api, never()).profile(any(), any());
    }

    @Test
    void noConnectedAccountIsUnknown() {
        when(api.isConfigured()).thenReturn(true);
        when(accounts.getAllActiveByUserIdAndPlatform(7L, Platform.TIKTOK)).thenReturn(List.of());
        Application application = application(PROMO, Platform.TIKTOK);

        assertThat(checker(true).check(application)).isEqualTo(PlacementCheck.UNKNOWN);
        assertThat(application.link().getCheckDetail()).isEqualTo("Нет подключённого аккаунта TikTok");
    }

    @Test
    void linkInProfileIsFoundByHandle() {
        when(api.isConfigured()).thenReturn(true);
        when(accounts.getAllActiveByUserIdAndPlatform(7L, Platform.TIKTOK))
                .thenReturn(List.of(account("@anya", "tt-1")));
        when(api.profile(Platform.TIKTOK, new ProfileRef(ProfileRef.Kind.HANDLE, "anya")))
                .thenReturn(profileWith(List.of("https://other.example.com", PROMO)));
        Application application = application(PROMO, Platform.TIKTOK);

        assertThat(checker(true).check(application)).isEqualTo(PlacementCheck.FOUND);
        assertThat(application.link().getCheckState()).isEqualTo(PlacementCheck.FOUND);
        assertThat(application.link().getCheckDetail()).isEqualTo("Ссылка в профиле @anya: " + PROMO);
    }

    @Test
    void otherLinksMeanMissing() {
        when(api.isConfigured()).thenReturn(true);
        when(accounts.getAllActiveByUserIdAndPlatform(7L, Platform.INSTAGRAM))
                .thenReturn(List.of(account("anya", "ig-1"), account("anya_two", "ig-2")));
        when(api.profile(Platform.INSTAGRAM, new ProfileRef(ProfileRef.Kind.HANDLE, "anya")))
                .thenReturn(profileWith(List.of("https://other.example.com")));
        when(api.profile(Platform.INSTAGRAM, new ProfileRef(ProfileRef.Kind.HANDLE, "anya_two")))
                .thenReturn(profileWith(List.of()));
        Application application = application(PROMO, Platform.INSTAGRAM);

        assertThat(checker(true).check(application)).isEqualTo(PlacementCheck.MISSING);
        assertThat(application.link().getCheckDetail()).isEqualTo("В профиле другие ссылки: https://other.example.com");
    }

    @Test
    void emptyProfileLinksMeanMissing() {
        when(api.isConfigured()).thenReturn(true);
        when(accounts.getAllActiveByUserIdAndPlatform(7L, Platform.TIKTOK))
                .thenReturn(List.of(account("anya", "tt-1")));
        when(api.profile(any(), any())).thenReturn(profileWith(List.of()));
        Application application = application(PROMO, Platform.TIKTOK);

        assertThat(checker(true).check(application)).isEqualTo(PlacementCheck.MISSING);
        assertThat(application.link().getCheckDetail()).isEqualTo("В профиле нет ни одной ссылки");
    }

    @Test
    void failedProfilesAreNotAPenalty() {
        when(api.isConfigured()).thenReturn(true);
        when(accounts.getAllActiveByUserIdAndPlatform(7L, Platform.TIKTOK))
                .thenReturn(List.of(account("anya", "tt-1"), account("@second", "tt-2")));
        when(api.profile(Platform.TIKTOK, new ProfileRef(ProfileRef.Kind.HANDLE, "anya")))
                .thenThrow(new ScrapeCreatorsException(404, "not found"));
        when(api.profile(Platform.TIKTOK, new ProfileRef(ProfileRef.Kind.HANDLE, "second")))
                .thenThrow(new IllegalStateException("timeout"));
        Application application = application(PROMO, Platform.TIKTOK);

        assertThat(checker(true).check(application)).isEqualTo(PlacementCheck.UNKNOWN);
        assertThat(application.link().getCheckDetail())
                .isEqualTo("Профиль сейчас не открылся (@anya, @second) — попробуйте проверить позже");
    }

    @Test
    void youtubeChannelIsCheckedByIdAndUnreadableLinksAreUnknown() {
        when(api.isConfigured()).thenReturn(true);
        when(accounts.getAllActiveByUserIdAndPlatform(7L, Platform.YOUTUBE_SHORTS))
                .thenReturn(List.of(account(null, CHANNEL_ID), account(" ", "not-a-channel")));
        when(api.profile(Platform.YOUTUBE_SHORTS, new ProfileRef(ProfileRef.Kind.CHANNEL_ID, CHANNEL_ID)))
                .thenReturn(profileWith(null));
        Application application = application(PROMO, Platform.YOUTUBE_SHORTS);

        assertThat(checker(true).check(application)).isEqualTo(PlacementCheck.UNKNOWN);
        assertThat(application.link().getCheckDetail())
                .isEqualTo("YouTube Shorts не отдаёт ссылки профиля автоматически — проверит модератор по скриншоту");
    }

    @Test
    void youtubeChannelFailureIsLabelledByChannelId() {
        when(api.isConfigured()).thenReturn(true);
        when(accounts.getAllActiveByUserIdAndPlatform(7L, Platform.YOUTUBE_SHORTS))
                .thenReturn(List.of(account(null, CHANNEL_ID)));
        when(api.profile(any(), any())).thenThrow(new ScrapeCreatorsException(500, "boom"));
        Application application = application(PROMO, Platform.YOUTUBE_SHORTS);

        assertThat(checker(true).check(application)).isEqualTo(PlacementCheck.UNKNOWN);
        assertThat(application.link().getCheckDetail()).contains(new ProfileRef(ProfileRef.Kind.CHANNEL_ID, CHANNEL_ID).label());
    }
}
