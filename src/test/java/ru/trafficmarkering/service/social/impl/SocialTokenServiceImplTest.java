package ru.trafficmarkering.service.social.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.model.social.SocialAccountStatus;
import ru.trafficmarkering.model.social.SocialLinkMethod;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.repository.SaverSocialAccount;
import ru.trafficmarkering.service.social.RefreshedToken;
import ru.trafficmarkering.service.social.SocialOAuthProvider;
import ru.trafficmarkering.util.TokenCipher;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SocialTokenServiceImplTest {

    private static final Long USER_ID = 5L;

    private final TokenCipher cipher = new TokenCipher("test-secret");
    private final GetterSocialAccount getterSocialAccount = mock(GetterSocialAccount.class);
    private final SaverSocialAccount saverSocialAccount = mock(SaverSocialAccount.class);
    private final SocialOAuthProvider youtube = provider(Platform.YOUTUBE_SHORTS, Duration.ofMinutes(5), false);
    private final SocialOAuthProvider tiktok = provider(Platform.TIKTOK, Duration.ofMinutes(5), false);
    private final SocialOAuthProvider instagram = provider(Platform.INSTAGRAM, Duration.ofDays(15), true);

    private final RecordingTransactions transactions = new RecordingTransactions();

    private final SocialTokenServiceImpl service = new SocialTokenServiceImpl(
            List.of(youtube, tiktok, instagram), getterSocialAccount, saverSocialAccount, cipher, transactions);

    @BeforeEach
    void setUp() {
        when(saverSocialAccount.save(any())).thenAnswer(inv -> {
            assertThat(transactions.active).as("аккаунт сохраняется в своей транзакции").isTrue();
            return inv.getArgument(0);
        });
    }

    /**
     * Новый refresh_token фиксируется в своей транзакции: расчёт, внутри которого понадобился токен,
     * может откатиться с 400, а TikTok старый refresh_token второй раз не примет.
     */
    @Test
    void refreshedTokenIsCommittedInItsOwnTransaction() {
        SocialAccount account = linked(Platform.TIKTOK, Instant.now().minus(Duration.ofMinutes(1)));
        when(tiktok.refresh("old-access", "refresh")).thenReturn(Optional.of(
                new RefreshedToken("new-access", "new-refresh", Instant.now().plus(Duration.ofHours(24)))));
        when(getterSocialAccount.getByIdForUpdate(account.getId())).thenAnswer(inv -> {
            assertThat(transactions.active).as("блокировка берётся в своей транзакции").isTrue();
            return Optional.of(account);
        });

        Optional<String> token = service.accessToken(USER_ID, Platform.TIKTOK);

        assertThat(token).contains("new-access");
        assertThat(cipher.decrypt(account.getRefreshToken())).isEqualTo("new-refresh");
        assertThat(transactions.begun).singleElement().satisfies(definition -> assertThat(
                definition.getPropagationBehavior()).isEqualTo(TransactionDefinition.PROPAGATION_REQUIRES_NEW));
        assertThat(transactions.commits).isEqualTo(1);
        assertThat(transactions.active).isFalse();
        verify(saverSocialAccount).save(account);
    }

    /** Живой токен отдаётся без отдельной транзакции и без блокировки строки. */
    @Test
    void liveTokenNeedsNoOwnTransactionOrLock() {
        linked(Platform.YOUTUBE_SHORTS, Instant.now().plus(Duration.ofHours(1)));

        Optional<String> token = service.accessToken(USER_ID, Platform.YOUTUBE_SHORTS);

        assertThat(token).contains("old-access");
        assertThat(transactions.begun).isEmpty();
        verify(getterSocialAccount, never()).getByIdForUpdate(any());
    }

    /** Аккаунт, найденный в транзакции вызывающего, не меняется: её flush не перетрёт новый токен старым. */
    @Test
    void accountFromCallerContextIsNotModified() {
        SocialAccount callerCopy = account(Platform.TIKTOK, Instant.now().minus(Duration.ofMinutes(1)));
        SocialAccount locked = account(Platform.TIKTOK, callerCopy.getTokenExpiresAt());
        locked.setId(callerCopy.getId());
        String callerAccess = callerCopy.getAccessToken();
        when(getterSocialAccount.getActiveByUserIdAndPlatform(USER_ID, Platform.TIKTOK))
                .thenReturn(Optional.of(callerCopy));
        when(getterSocialAccount.getByIdForUpdate(callerCopy.getId())).thenReturn(Optional.of(locked));
        when(tiktok.refresh("old-access", "refresh")).thenReturn(Optional.of(
                new RefreshedToken("new-access", "new-refresh", Instant.now().plus(Duration.ofHours(24)))));

        assertThat(service.accessToken(USER_ID, Platform.TIKTOK)).contains("new-access");

        assertThat(callerCopy.getAccessToken()).isEqualTo(callerAccess);
        assertThat(cipher.decrypt(locked.getAccessToken())).isEqualTo("new-access");
        verify(saverSocialAccount).save(locked);
    }

    /** Google не ответил за 10 секунд: это сбой площадки, а не отзыв доступа — привязка остаётся живой. */
    @Test
    void timeoutOnRefreshKeepsAccountActive() {
        SocialAccount account = linked(Platform.YOUTUBE_SHORTS, Instant.now().minus(Duration.ofHours(2)));
        when(youtube.refresh("old-access", "refresh")).thenThrow(new ResponseStatusException(
                HttpStatus.BAD_GATEWAY, "YouTube не ответил", new ResourceAccessException("Read timed out")));

        Optional<String> token = service.accessToken(USER_ID, Platform.YOUTUBE_SHORTS);

        assertThat(token).isEmpty();
        assertThat(account.getStatus()).isEqualTo(SocialAccountStatus.ACTIVE);
        verify(saverSocialAccount, never()).save(any());
    }

    @Test
    void serverErrorOnRefreshKeepsAccountActive() {
        SocialAccount account = linked(Platform.YOUTUBE_SHORTS, Instant.now().minus(Duration.ofHours(2)));
        when(youtube.refresh("old-access", "refresh")).thenThrow(new ResponseStatusException(
                HttpStatus.BAD_GATEWAY, "YouTube не ответил",
                new HttpServerErrorException(HttpStatus.SERVICE_UNAVAILABLE)));

        service.accessToken(USER_ID, Platform.YOUTUBE_SHORTS);

        assertThat(account.getStatus()).isEqualTo(SocialAccountStatus.ACTIVE);
        verify(saverSocialAccount, never()).save(any());
    }

    /** invalid_grant: refresh_token отозван — без повторной привязки токена не будет. */
    @Test
    void rejectedRefreshTokenExpiresAccount() {
        SocialAccount account = linked(Platform.YOUTUBE_SHORTS, Instant.now().minus(Duration.ofHours(2)));
        when(youtube.refresh("old-access", "refresh")).thenThrow(new ResponseStatusException(
                HttpStatus.BAD_GATEWAY, "YouTube не ответил",
                new HttpClientErrorException(HttpStatus.BAD_REQUEST, "invalid_grant")));

        Optional<String> token = service.accessToken(USER_ID, Platform.YOUTUBE_SHORTS);

        assertThat(token).isEmpty();
        assertThat(account.getStatus()).isEqualTo(SocialAccountStatus.EXPIRED);
        verify(saverSocialAccount).save(account);
    }

    /** Instagram продлевает только живой токен: обновляем за 15 дней до истечения, а не за 5 минут. */
    @Test
    void instagramTokenIsRenewedWellBeforeExpiry() {
        SocialAccount account = linked(Platform.INSTAGRAM, Instant.now().plus(Duration.ofDays(10)));
        Instant renewedUntil = Instant.now().plus(Duration.ofDays(60));
        when(instagram.refresh("old-access", "refresh"))
                .thenReturn(Optional.of(new RefreshedToken("new-access", null, renewedUntil)));

        Optional<String> token = service.accessToken(USER_ID, Platform.INSTAGRAM);

        assertThat(token).contains("new-access");
        assertThat(account.getTokenExpiresAt()).isEqualTo(renewedUntil);
        assertThat(cipher.decrypt(account.getAccessToken())).isEqualTo("new-access");
        assertThat(account.getStatus()).isEqualTo(SocialAccountStatus.ACTIVE);
    }

    /** Ранняя попытка продления не удалась, но токен ещё жив — им и пользуемся. */
    @Test
    void failedEarlyRenewalStillReturnsLiveToken() {
        SocialAccount account = linked(Platform.INSTAGRAM, Instant.now().plus(Duration.ofDays(10)));
        when(instagram.refresh("old-access", "refresh")).thenThrow(new ResponseStatusException(
                HttpStatus.BAD_GATEWAY, "Instagram не ответил", new ResourceAccessException("Connection reset")));

        Optional<String> token = service.accessToken(USER_ID, Platform.INSTAGRAM);

        assertThat(token).contains("old-access");
        assertThat(account.getStatus()).isEqualTo(SocialAccountStatus.ACTIVE);
    }

    @Test
    void otherPlatformsKeepShortRefreshMargin() {
        linked(Platform.TIKTOK, Instant.now().plus(Duration.ofDays(10)));

        Optional<String> token = service.accessToken(USER_ID, Platform.TIKTOK);

        assertThat(token).contains("old-access");
        verify(tiktok, never()).refresh(any(), any());
    }

    /** Пока ждали блокировку, параллельный запрос уже обновил токен: второй раз refresh_token не тратим. */
    @Test
    void tokenRefreshedConcurrentlyIsReusedWithoutSecondRefresh() {
        SocialAccount stale = linked(Platform.TIKTOK, Instant.now().minus(Duration.ofMinutes(1)));
        SocialAccount fresh = account(Platform.TIKTOK, Instant.now().plus(Duration.ofHours(23)));
        fresh.setId(stale.getId());
        fresh.setAccessToken(cipher.encrypt("refreshed-by-other-request"));
        when(getterSocialAccount.getByIdForUpdate(stale.getId())).thenReturn(Optional.of(fresh));

        Optional<String> token = service.accessToken(USER_ID, Platform.TIKTOK);

        assertThat(token).contains("refreshed-by-other-request");
        verify(tiktok, never()).refresh(any(), any());
    }

    @Test
    void dueForRenewalLooksOnlyAtPlatformsThatRenewLiveTokens() {
        SocialAccount account = account(Platform.INSTAGRAM, Instant.now().plus(Duration.ofDays(3)));
        when(getterSocialAccount.getActiveWithTokenExpiringBefore(eq(Platform.INSTAGRAM), any()))
                .thenReturn(List.of(account));

        List<UUID> due = service.dueForRenewal();

        assertThat(due).containsExactly(account.getId());
        ArgumentCaptor<Instant> before = ArgumentCaptor.forClass(Instant.class);
        verify(getterSocialAccount).getActiveWithTokenExpiringBefore(eq(Platform.INSTAGRAM), before.capture());
        assertThat(before.getValue()).isAfter(Instant.now().plus(Duration.ofDays(14)));
        verify(getterSocialAccount, never()).getActiveWithTokenExpiringBefore(eq(Platform.YOUTUBE_SHORTS), any());
        verify(getterSocialAccount, never()).getActiveWithTokenExpiringBefore(eq(Platform.TIKTOK), any());
    }

    @Test
    void renewRefreshesActiveAccountById() {
        SocialAccount account = account(Platform.INSTAGRAM, Instant.now().plus(Duration.ofDays(5)));
        when(getterSocialAccount.getById(account.getId())).thenReturn(Optional.of(account));
        when(getterSocialAccount.getByIdForUpdate(account.getId())).thenReturn(Optional.of(account));
        when(instagram.refresh("old-access", "refresh")).thenReturn(Optional.of(
                new RefreshedToken("new-access", null, Instant.now().plus(Duration.ofDays(60)))));

        service.renew(account.getId());

        assertThat(cipher.decrypt(account.getAccessToken())).isEqualTo("new-access");
        verify(saverSocialAccount).save(account);
    }

    private SocialAccount linked(Platform platform, Instant expiresAt) {
        SocialAccount account = account(platform, expiresAt);
        when(getterSocialAccount.getActiveByUserIdAndPlatform(USER_ID, platform)).thenReturn(Optional.of(account));
        when(getterSocialAccount.getByIdForUpdate(account.getId())).thenReturn(Optional.of(account));
        return account;
    }

    private SocialAccount account(Platform platform, Instant expiresAt) {
        return SocialAccount.builder()
                .id(UUID.randomUUID())
                .platform(platform)
                .externalId("ext-" + platform)
                .accessToken(cipher.encrypt("old-access"))
                .refreshToken(cipher.encrypt("refresh"))
                .tokenExpiresAt(expiresAt)
                .status(SocialAccountStatus.ACTIVE)
                .linkMethod(SocialLinkMethod.OAUTH)
                .build();
    }

    /** Учитывает транзакции, которые открывает сервис: какие, сколько зафиксировано, идёт ли сейчас. */
    private static final class RecordingTransactions implements PlatformTransactionManager {

        private final List<TransactionDefinition> begun = new ArrayList<>();
        private boolean active;
        private int commits;

        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
            begun.add(definition);
            active = true;
            return new SimpleTransactionStatus();
        }

        @Override
        public void commit(TransactionStatus status) {
            active = false;
            commits++;
        }

        @Override
        public void rollback(TransactionStatus status) {
            active = false;
        }
    }

    private static SocialOAuthProvider provider(Platform platform, Duration margin, boolean renewsOnlyLiveToken) {
        SocialOAuthProvider provider = mock(SocialOAuthProvider.class);
        when(provider.platform()).thenReturn(platform);
        when(provider.isConfigured()).thenReturn(true);
        when(provider.refreshMargin()).thenReturn(margin);
        when(provider.renewsOnlyLiveToken()).thenReturn(renewsOnlyLiveToken);
        return provider;
    }
}
