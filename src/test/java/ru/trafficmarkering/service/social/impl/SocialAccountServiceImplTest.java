package ru.trafficmarkering.service.social.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.social.SocialAccountDTO;
import ru.trafficmarkering.dto.social.SocialAuthorizeResponseDTO;
import ru.trafficmarkering.dto.social.SocialModeDTO;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.social.SocialAccount;
import ru.trafficmarkering.model.social.SocialAccountStatus;
import ru.trafficmarkering.model.social.SocialLinkMethod;
import ru.trafficmarkering.repository.GetterSocialAccount;
import ru.trafficmarkering.repository.SaverSocialAccount;
import ru.trafficmarkering.repository.SocialAccountDeleter;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.scrape.ScrapeCreatorsApi;
import ru.trafficmarkering.service.social.OAuthStateService;
import ru.trafficmarkering.service.social.SocialAccountData;
import ru.trafficmarkering.service.social.SocialIntegration;
import ru.trafficmarkering.service.social.SocialOAuthProvider;
import ru.trafficmarkering.util.TokenCipher;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SocialAccountServiceImplTest {

    private static final String REDIRECT = "https://api.offer.test/api/social/callback/tiktok";

    private final SocialOAuthProvider tiktok = mock(SocialOAuthProvider.class);
    private final SocialOAuthProvider instagram = mock(SocialOAuthProvider.class);
    private final GetterSocialAccount getter = mock(GetterSocialAccount.class);
    private final SaverSocialAccount saver = mock(SaverSocialAccount.class);
    private final SocialAccountDeleter deleter = mock(SocialAccountDeleter.class);
    private final CurrentUserService currentUser = mock(CurrentUserService.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final OAuthStateService stateService = mock(OAuthStateService.class);
    private final ScrapeCreatorsApi scrapeApi = mock(ScrapeCreatorsApi.class);
    private final TokenCipher cipher = new TokenCipher("cipher-secret");

    private final User creator = User.builder().id(10L).name("Креатор").role(Role.CREATOR).build();
    private final User otherCreator = User.builder().id(11L).name("Другой").role(Role.CREATOR).build();

    @BeforeEach
    void setUp() {
        when(tiktok.slug()).thenReturn("tiktok");
        when(tiktok.platform()).thenReturn(Platform.TIKTOK);
        when(tiktok.isConfigured()).thenReturn(true);
        when(instagram.slug()).thenReturn("instagram");
        when(instagram.platform()).thenReturn(Platform.INSTAGRAM);
        when(instagram.isConfigured()).thenReturn(false);
        when(currentUser.require(Role.CREATOR)).thenReturn(creator);
        when(saver.save(any(SocialAccount.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    private SocialAccountServiceImpl service(boolean scrape) {
        return new SocialAccountServiceImpl(List.of(tiktok, instagram), getter, saver, deleter, currentUser,
                userRepository, stateService, cipher, new SocialIntegration(scrape), scrapeApi,
                "https://api.offer.test/", "https://offer.test/");
    }

    // ── mode ──────────────────────────────────────────────────────────────────

    @Test
    void modeIsOauthAvailableWhenAnyProviderConfigured() {
        assertThat(service(false).mode()).isEqualTo(new SocialModeDTO("OAUTH", true));

        when(tiktok.isConfigured()).thenReturn(false);
        assertThat(service(false).mode()).isEqualTo(new SocialModeDTO("OAUTH", false));
    }

    @Test
    void modeUnderScrapeFlagDependsOnScrapeCreatorsKey() {
        when(scrapeApi.isConfigured()).thenReturn(true);
        assertThat(service(true).mode()).isEqualTo(new SocialModeDTO("SCRAPE", true));

        when(scrapeApi.isConfigured()).thenReturn(false);
        assertThat(service(true).mode()).isEqualTo(new SocialModeDTO("SCRAPE", false));
    }

    // ── listMine ──────────────────────────────────────────────────────────────

    @Test
    void listMineReturnsAccountsOfCurrentCreator() {
        when(getter.getByUserId(10L)).thenReturn(List.of(account(creator, "tt-1")));

        List<SocialAccountDTO> list = service(false).listMine();

        assertThat(list).singleElement().satisfies(dto -> {
            assertThat(dto.externalId()).isEqualTo("tt-1");
            assertThat(dto.platform()).isEqualTo("TIKTOK");
            assertThat(dto.status()).isEqualTo("ACTIVE");
        });
    }

    // ── authorize ─────────────────────────────────────────────────────────────

    @Test
    void authorizeBuildsConsentUrlWithSignedStateAndBackRedirect() {
        when(stateService.issue(10L, Platform.TIKTOK)).thenReturn("signed-state");
        when(tiktok.authorizationUrl("signed-state", REDIRECT)).thenReturn("https://tiktok/consent");

        SocialAuthorizeResponseDTO response = service(false).authorize("TikTok");

        assertThat(response.platform()).isEqualTo("TIKTOK");
        assertThat(response.authorizationUrl()).isEqualTo("https://tiktok/consent");
    }

    @Test
    void authorizeRejectsUnknownUnconfiguredAndScrapeMode() {
        assertStatus(() -> service(false).authorize("vk"), HttpStatus.NOT_FOUND);
        assertStatus(() -> service(false).authorize(null), HttpStatus.NOT_FOUND);
        assertStatus(() -> service(false).authorize("instagram"), HttpStatus.SERVICE_UNAVAILABLE);
        assertStatus(() -> service(true).authorize("tiktok"), HttpStatus.CONFLICT);
        verifyNoInteractions(stateService);
    }

    // ── connect ───────────────────────────────────────────────────────────────

    @Test
    void connectCreatesAccountWithEncryptedTokens() {
        Instant expires = Instant.parse("2027-01-01T00:00:00Z");
        when(stateService.verify("st", Platform.TIKTOK)).thenReturn(10L);
        when(userRepository.findById(10L)).thenReturn(Optional.of(creator));
        when(tiktok.exchangeCode("code", REDIRECT)).thenReturn(new SocialAccountData("tt-1", "dancer", "Dancer",
                "https://cdn/a.jpg", 1200L, "plain-access", "plain-refresh", expires, "video.list"));
        when(getter.getByPlatformAndExternalId(Platform.TIKTOK, "tt-1")).thenReturn(Optional.empty());

        SocialAccountDTO dto = service(false).connect("tiktok", "code", "st");

        ArgumentCaptor<SocialAccount> saved = ArgumentCaptor.forClass(SocialAccount.class);
        verify(saver).save(saved.capture());
        SocialAccount account = saved.getValue();
        assertThat(account.getUser()).isSameAs(creator);
        assertThat(account.getPlatform()).isEqualTo(Platform.TIKTOK);
        assertThat(account.getLinkMethod()).isEqualTo(SocialLinkMethod.OAUTH);
        assertThat(account.getStatus()).isEqualTo(SocialAccountStatus.ACTIVE);
        assertThat(account.getFollowers()).isEqualTo(1200L);
        assertThat(account.getScopes()).isEqualTo("video.list");
        assertThat(account.getTokenExpiresAt()).isEqualTo(expires);
        assertThat(account.getAccessToken()).isNotEqualTo("plain-access");
        assertThat(cipher.decrypt(account.getAccessToken())).isEqualTo("plain-access");
        assertThat(cipher.decrypt(account.getRefreshToken())).isEqualTo("plain-refresh");
        assertThat(dto.username()).isEqualTo("dancer");
        assertThat(dto.tokenExpiresAt()).isEqualTo("2027-01-01T00:00:00Z");
    }

    @Test
    void reconnectRefreshesOwnExpiredAccount() {
        SocialAccount existing = account(creator, "tt-1");
        existing.setStatus(SocialAccountStatus.EXPIRED);
        existing.setUsername("old-name");
        when(stateService.verify("st", Platform.TIKTOK)).thenReturn(10L);
        when(userRepository.findById(10L)).thenReturn(Optional.of(creator));
        when(tiktok.exchangeCode(anyString(), anyString())).thenReturn(new SocialAccountData("tt-1", "new-name",
                null, null, null, "acc", null, null, null));
        when(getter.getByPlatformAndExternalId(Platform.TIKTOK, "tt-1")).thenReturn(Optional.of(existing));

        service(false).connect("tiktok", "code", "st");

        verify(saver).save(existing);
        assertThat(existing.getStatus()).isEqualTo(SocialAccountStatus.ACTIVE);
        assertThat(existing.getUsername()).isEqualTo("new-name");
        assertThat(existing.getRefreshToken()).isNull();
    }

    @Test
    void connectOfAccountLinkedToAnotherCreatorIsConflict() {
        when(stateService.verify("st", Platform.TIKTOK)).thenReturn(10L);
        when(userRepository.findById(10L)).thenReturn(Optional.of(creator));
        when(tiktok.exchangeCode(anyString(), anyString())).thenReturn(new SocialAccountData("tt-1", "u",
                null, null, null, "acc", null, null, null));
        when(getter.getByPlatformAndExternalId(Platform.TIKTOK, "tt-1"))
                .thenReturn(Optional.of(account(otherCreator, "tt-1")));

        assertStatus(() -> service(false).connect("tiktok", "code", "st"), HttpStatus.CONFLICT);
        verify(saver, never()).save(any());
    }

    @Test
    void connectValidatesCodeStateAndUser() {
        assertStatus(() -> service(true).connect("tiktok", "c", "st"), HttpStatus.CONFLICT);
        assertStatus(() -> service(false).connect("vk", "c", "st"), HttpStatus.NOT_FOUND);
        assertStatus(() -> service(false).connect("tiktok", " ", "st"), HttpStatus.BAD_REQUEST);

        when(stateService.verify("st", Platform.TIKTOK)).thenReturn(99L);
        when(userRepository.findById(99L)).thenReturn(Optional.empty());
        assertStatus(() -> service(false).connect("tiktok", "c", "st"), HttpStatus.UNAUTHORIZED);

        User customer = User.builder().id(98L).role(Role.CUSTOMER).build();
        when(stateService.verify("st2", Platform.TIKTOK)).thenReturn(98L);
        when(userRepository.findById(98L)).thenReturn(Optional.of(customer));
        assertStatus(() -> service(false).connect("tiktok", "c", "st2"), HttpStatus.FORBIDDEN);

        verify(tiktok, never()).exchangeCode(any(), any());
    }

    // ── disconnect ────────────────────────────────────────────────────────────

    @Test
    void creatorDisconnectsOwnAccount() {
        SocialAccount own = account(creator, "tt-1");
        when(getter.getById(own.getId())).thenReturn(Optional.of(own));

        service(false).disconnect(own.getId());

        verify(deleter).deleteById(own.getId());
    }

    @Test
    void creatorCannotDisconnectForeignOrMissingAccount() {
        SocialAccount foreign = account(otherCreator, "tt-2");
        when(getter.getById(foreign.getId())).thenReturn(Optional.of(foreign));
        UUID missing = UUID.randomUUID();
        when(getter.getById(missing)).thenReturn(Optional.empty());

        assertStatus(() -> service(false).disconnect(foreign.getId()), HttpStatus.FORBIDDEN);
        assertStatus(() -> service(false).disconnect(missing), HttpStatus.NOT_FOUND);
        verifyNoInteractions(deleter);
    }

    @Test
    void adminDisconnectsAnyAccount() {
        User admin = User.builder().id(1L).role(Role.ADMIN).build();
        when(currentUser.require(Role.CREATOR)).thenReturn(admin);
        SocialAccount foreign = account(otherCreator, "tt-2");
        when(getter.getById(foreign.getId())).thenReturn(Optional.of(foreign));

        service(false).disconnect(foreign.getId());

        verify(deleter).deleteById(foreign.getId());
    }

    // ── frontRedirect ─────────────────────────────────────────────────────────

    @Test
    void frontRedirectGoesToProfileWithEncodedMessage() {
        assertThat(service(false).frontRedirect("tiktok", "connected", "Привет мир"))
                .startsWith("https://offer.test/app/profile?social=tiktok&status=connected&message=")
                .doesNotContain(" ")
                .contains("%D0%9F");
        assertThat(service(false).frontRedirect("youtube", "denied", null))
                .isEqualTo("https://offer.test/app/profile?social=youtube&status=denied");
        assertThat(service(false).frontRedirect("youtube", "denied", ""))
                .isEqualTo("https://offer.test/app/profile?social=youtube&status=denied");
    }

    private SocialAccount account(User owner, String externalId) {
        return SocialAccount.builder()
                .id(UUID.randomUUID())
                .user(owner)
                .platform(Platform.TIKTOK)
                .externalId(externalId)
                .status(SocialAccountStatus.ACTIVE)
                .build();
    }

    private static void assertStatus(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, HttpStatus status) {
        assertThatThrownBy(call).isInstanceOfSatisfying(ResponseStatusException.class,
                e -> assertThat(e.getStatusCode()).isEqualTo(status));
    }
}
