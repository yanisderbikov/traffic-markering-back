package ru.trafficmarkering.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.auth.JwtTokenService;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class JwtAuthFilterTest {

    private static final String TOKEN = "user-jwt";

    private final JwtTokenService jwtTokenService = mock(JwtTokenService.class);
    private final UserRepository userRepository = mock(UserRepository.class);
    private final JwtAuthFilter filter = new JwtAuthFilter(jwtTokenService, userRepository);

    @AfterEach
    void clearContext() {
        SecurityContextHolder.clearContext();
    }

    private MockFilterChain run(String header, String value) throws Exception {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/tech/applications");
        if (header != null) {
            request.addHeader(header, value);
        }
        MockFilterChain chain = new MockFilterChain();
        filter.doFilter(request, new MockHttpServletResponse(), chain);
        return chain;
    }

    private void userToken(String username, Role roleInToken) {
        when(jwtTokenService.isValid(TOKEN)).thenReturn(true);
        when(jwtTokenService.getUsername(TOKEN)).thenReturn(username);
        when(jwtTokenService.getRole(TOKEN)).thenReturn(roleInToken);
    }

    private static User user(String username, Role role) {
        return User.builder().id(1L).username(username).name("Аня").role(role).build();
    }

    private static Authentication authentication() {
        return SecurityContextHolder.getContext().getAuthentication();
    }

    @Test
    void demotedUserGetsRoleFromDatabaseNotFromToken() throws Exception {
        userToken("ex-admin@traffic.ru", Role.ADMIN);
        when(userRepository.findByUsername("ex-admin@traffic.ru"))
                .thenReturn(Optional.of(user("ex-admin@traffic.ru", Role.CREATOR)));

        MockFilterChain chain = run("Authorization", "Bearer " + TOKEN);

        assertThat(authentication().getPrincipal()).isEqualTo("ex-admin@traffic.ru");
        assertThat(authentication().getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_CREATOR");
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void superAdminFromDatabaseGetsImpliedRoles() throws Exception {
        userToken("boss@traffic.ru", Role.CUSTOMER);
        when(userRepository.findByUsername("boss@traffic.ru"))
                .thenReturn(Optional.of(user("boss@traffic.ru", Role.SUPER_ADMIN)));

        run("Authorization", "Bearer " + TOKEN);

        assertThat(authentication().getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactlyInAnyOrder("ROLE_SUPER_ADMIN", "ROLE_ADMIN", "ROLE_FINANCE_MANAGER",
                        "ROLE_CUSTOMER", "ROLE_CREATOR");
    }

    @Test
    void unknownAccountStaysAnonymousButRequestGoesOn() throws Exception {
        userToken("gone@traffic.ru", Role.ADMIN);
        when(userRepository.findByUsername("gone@traffic.ru")).thenReturn(Optional.empty());

        MockFilterChain chain = run("Authorization", "Bearer " + TOKEN);

        assertThat(authentication()).isNull();
        assertThat(chain.getRequest()).isNotNull();
    }

    @Test
    void telegramAccountIsFoundByItsTgLogin() throws Exception {
        userToken("tg:777", Role.CREATOR);
        when(userRepository.findByUsername("tg:777")).thenReturn(Optional.of(user("tg:777", Role.CREATOR)));

        run("Authorization", "Bearer " + TOKEN);

        assertThat(authentication().getPrincipal()).isEqualTo("tg:777");
        assertThat(authentication().getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_CREATOR");
    }

    @Test
    void serviceTokenDoesNotTouchDatabase() throws Exception {
        when(jwtTokenService.isServiceToken("service-secret")).thenReturn(true);

        run("X-Auth-Token", "service-secret");

        assertThat(authentication().getPrincipal()).isEqualTo("service");
        assertThat(authentication().getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_SERVICE");
        verifyNoInteractions(userRepository);
    }

    @Test
    void serviceSecretInBearerStillWorks() throws Exception {
        when(jwtTokenService.isServiceToken("service-secret")).thenReturn(true);

        run("Authorization", "Bearer service-secret");

        assertThat(authentication().getAuthorities()).extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_SERVICE");
        verifyNoInteractions(userRepository);
    }

    @Test
    void invalidTokenSkipsDatabase() throws Exception {
        when(jwtTokenService.isValid(TOKEN)).thenReturn(false);

        run("Authorization", "Bearer " + TOKEN);

        assertThat(authentication()).isNull();
        verify(userRepository, never()).findByUsername(anyString());
    }
}
