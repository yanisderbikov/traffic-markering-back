package ru.trafficmarkering.service.social.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.model.social.SocialAccountStatus;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.repository.SaverSocialAccount;
import ru.trafficmarkering.service.social.RefreshedToken;
import ru.trafficmarkering.service.social.SocialOAuthProvider;
import ru.trafficmarkering.util.TokenCipher;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Выдача токена площадки: расшифровка, обновление перед истечением, пометка «истёк» при любой беде */
class SocialTokenServiceImplTest {

    private static final Long USER = 5L;

    private final SocialOAuthProvider tiktok = mock(SocialOAuthProvider.class);
    private final GetterSocialAccount getter = mock(GetterSocialAccount.class);
    private final SaverSocialAccount saver = mock(SaverSocialAccount.class);
    private final TokenCipher cipher = new TokenCipher("token-secret");

    private final SocialTokenServiceImpl service;

    SocialTokenServiceImplTest() {
        when(tiktok.platform()).thenReturn(Platform.TIKTOK);
        service = new SocialTokenServiceImpl(List.of(tiktok), getter, saver, cipher);
    }

    @BeforeEach
    void setUp() {
        when(tiktok.isConfigured()).thenReturn(true);
    }

    @Test
    void noActiveAccountMeansNoToken() {
        when(getter.getActiveByUserIdAndPlatform(USER, Platform.TIKTOK)).thenReturn(Optional.empty());

        assertThat(service.accessToken(USER, Platform.TIKTOK)).isEmpty();
        verify(saver, never()).save(any());
    }

    @Test
    void freshTokenIsDecryptedWithoutRefresh() {
        SocialAccount account = account(Platform.TIKTOK, "acc", "ref", Instant.now().plusSeconds(3600));
        when(getter.getActiveByUserIdAndPlatform(USER, Platform.TIKTOK)).thenReturn(Optional.of(account));

        assertThat(service.accessToken(USER, Platform.TIKTOK)).contains("acc");
        verify(tiktok, never()).refresh(any(), any());
        verify(saver, never()).save(any());
    }

    @Test
    void tokenWithoutExpiryNeverRefreshes() {
        SocialAccount account = account(Platform.TIKTOK, "acc", null, null);
        when(getter.getActiveByUserIdAndPlatform(USER, Platform.TIKTOK)).thenReturn(Optional.of(account));

        assertThat(service.accessToken(USER, Platform.TIKTOK)).contains("acc");
    }

    @Test
    void expiringTokenIsRefreshedAndStoredEncrypted() {
        SocialAccount account = account(Platform.TIKTOK, "old", "ref", Instant.now().plusSeconds(60));
        when(getter.getActiveByUserIdAndPlatform(USER, Platform.TIKTOK)).thenReturn(Optional.of(account));
        Instant newExpiry = Instant.now().plusSeconds(86400);
        when(tiktok.refresh("old", "ref")).thenReturn(Optional.of(new RefreshedToken("new", "rotated", newExpiry)));

        assertThat(service.accessToken(USER, Platform.TIKTOK)).contains("new");

        verify(saver).save(account);
        assertThat(cipher.decrypt(account.getAccessToken())).isEqualTo("new");
        assertThat(cipher.decrypt(account.getRefreshToken())).isEqualTo("rotated");
        assertThat(account.getTokenExpiresAt()).isEqualTo(newExpiry);
        assertThat(account.getStatus()).isEqualTo(SocialAccountStatus.ACTIVE);
    }

    @Test
    void refreshWithoutNewRefreshTokenKeepsOldOne() {
        SocialAccount account = account(Platform.TIKTOK, "old", "ref", Instant.now().minusSeconds(10));
        String storedRefresh = account.getRefreshToken();
        when(getter.getActiveByUserIdAndPlatform(USER, Platform.TIKTOK)).thenReturn(Optional.of(account));
        when(tiktok.refresh("old", "ref")).thenReturn(Optional.of(new RefreshedToken("new", null, null)));

        assertThat(service.accessToken(USER, Platform.TIKTOK)).contains("new");
        assertThat(account.getRefreshToken()).isEqualTo(storedRefresh);
        assertThat(account.getTokenExpiresAt()).isNull();
    }

    @Test
    void refusedRefreshExpiresAccount() {
        SocialAccount account = account(Platform.TIKTOK, "old", "ref", Instant.now().minusSeconds(10));
        when(getter.getActiveByUserIdAndPlatform(USER, Platform.TIKTOK)).thenReturn(Optional.of(account));
        when(tiktok.refresh("old", "ref")).thenReturn(Optional.empty());

        assertThat(service.accessToken(USER, Platform.TIKTOK)).isEmpty();
        assertExpired(account);
    }

    @Test
    void failingRefreshExpiresAccount() {
        SocialAccount account = account(Platform.TIKTOK, "old", "ref", Instant.now().minusSeconds(10));
        when(getter.getActiveByUserIdAndPlatform(USER, Platform.TIKTOK)).thenReturn(Optional.of(account));
        when(tiktok.refresh("old", "ref")).thenThrow(new ResponseStatusException(HttpStatus.BAD_GATEWAY, "down"));

        assertThat(service.accessToken(USER, Platform.TIKTOK)).isEmpty();
        assertExpired(account);
    }

    @Test
    void unconfiguredProviderExpiresAccountThatNeedsRefresh() {
        SocialAccount account = account(Platform.TIKTOK, "old", "ref", Instant.now().minusSeconds(10));
        when(getter.getActiveByUserIdAndPlatform(USER, Platform.TIKTOK)).thenReturn(Optional.of(account));
        when(tiktok.isConfigured()).thenReturn(false);

        assertThat(service.accessToken(USER, Platform.TIKTOK)).isEmpty();
        assertExpired(account);
        verify(tiktok, never()).refresh(any(), any());
    }

    @Test
    void platformWithoutProviderExpiresAccountThatNeedsRefresh() {
        SocialAccount account = account(Platform.INSTAGRAM, "old", null, Instant.now().minusSeconds(10));
        when(getter.getActiveByUserIdAndPlatform(USER, Platform.INSTAGRAM)).thenReturn(Optional.of(account));

        assertThat(service.accessToken(USER, Platform.INSTAGRAM)).isEmpty();
        assertExpired(account);
    }

    @Test
    void undecryptableTokenExpiresAccount() {
        SocialAccount account = account(Platform.TIKTOK, "acc", null, null);
        account.setAccessToken(new TokenCipher("other-secret").encrypt("acc"));
        when(getter.getActiveByUserIdAndPlatform(USER, Platform.TIKTOK)).thenReturn(Optional.of(account));

        assertThat(service.accessToken(USER, Platform.TIKTOK)).isEmpty();
        assertExpired(account);
    }

    private void assertExpired(SocialAccount account) {
        assertThat(account.getStatus()).isEqualTo(SocialAccountStatus.EXPIRED);
        verify(saver).save(account);
    }

    private SocialAccount account(Platform platform, String access, String refresh, Instant expiresAt) {
        return SocialAccount.builder()
                .id(UUID.randomUUID())
                .platform(platform)
                .externalId("ext-1")
                .accessToken(cipher.encrypt(access))
                .refreshToken(cipher.encrypt(refresh))
                .tokenExpiresAt(expiresAt)
                .status(SocialAccountStatus.ACTIVE)
                .build();
    }
}
