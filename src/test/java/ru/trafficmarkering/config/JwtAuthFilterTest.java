package ru.trafficmarkering.config;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.service.auth.JwtTokenService;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class JwtAuthFilterTest {

    private JwtTokenService tokens;
    private JwtAuthFilter filter;
    private FilterChain chain;
    private MockHttpServletRequest request;
    private MockHttpServletResponse response;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        tokens = mock(JwtTokenService.class);
        filter = new JwtAuthFilter(tokens);
        chain = mock(FilterChain.class);
        request = new MockHttpServletRequest("GET", "/api/campaigns");
        response = new MockHttpServletResponse();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private Authentication auth() {
        return SecurityContextHolder.getContext().getAuthentication();
    }

    private static java.util.List<String> authorities(Authentication auth) {
        return auth.getAuthorities().stream().map(GrantedAuthority::getAuthority).sorted().toList();
    }

    @Test
    @DisplayName("Сервисный секрет в X-Auth-Token даёт роль SERVICE, JWT не разбирается")
    void serviceHeaderAuthenticatesAsService() throws Exception {
        request.addHeader("X-Auth-Token", "svc-secret");
        when(tokens.isServiceToken("svc-secret")).thenReturn(true);

        filter.doFilter(request, response, chain);

        assertThat(auth().getPrincipal()).isEqualTo("service");
        assertThat(authorities(auth())).containsExactly("ROLE_SERVICE");
        verify(tokens, never()).isValid(anyString());
        verify(chain).doFilter(request, response);
    }

    @Test
    @DisplayName("Сервисный секрет принимается и в Bearer")
    void serviceSecretInBearer() throws Exception {
        request.addHeader("Authorization", "Bearer svc-secret");
        when(tokens.isServiceToken("svc-secret")).thenReturn(true);

        filter.doFilter(request, response, chain);

        assertThat(auth().getPrincipal()).isEqualTo("service");
    }

    @Test
    @DisplayName("Валидный JWT кладёт логин и все подразумеваемые роли")
    void validJwtAuthenticatesWithImpliedRoles() throws Exception {
        request.addHeader("Authorization", "Bearer jwt");
        when(tokens.isValid("jwt")).thenReturn(true);
        when(tokens.getRole("jwt")).thenReturn(Role.ADMIN);
        when(tokens.getUsername("jwt")).thenReturn("admin@offer.ru");

        filter.doFilter(request, response, chain);

        assertThat(auth().getPrincipal()).isEqualTo("admin@offer.ru");
        assertThat(authorities(auth())).containsExactly("ROLE_ADMIN", "ROLE_CREATOR", "ROLE_CUSTOMER");
        verify(chain).doFilter(request, response);
    }

    @Test
    @DisplayName("JWT без роли не аутентифицирует, но запрос идёт дальше")
    void jwtWithoutRoleStaysAnonymous() throws Exception {
        request.addHeader("Authorization", "Bearer jwt");
        when(tokens.isValid("jwt")).thenReturn(true);
        when(tokens.getRole("jwt")).thenReturn(null);

        filter.doFilter(request, response, chain);

        assertThat(auth()).isNull();
        verify(tokens, never()).getUsername(any());
        verify(chain).doFilter(request, response);
    }

    @Test
    @DisplayName("Невалидный JWT и заголовок без Bearer игнорируются")
    void invalidOrMalformedHeaderIgnored() throws Exception {
        request.addHeader("Authorization", "Bearer broken");
        when(tokens.isValid("broken")).thenReturn(false);
        filter.doFilter(request, response, chain);
        assertThat(auth()).isNull();

        MockHttpServletRequest basic = new MockHttpServletRequest("GET", "/api/campaigns");
        basic.addHeader("Authorization", "Basic dXNlcjpwYXNz");
        filter.doFilter(basic, response, chain);
        assertThat(auth()).isNull();
        verify(tokens, never()).isValid("Basic dXNlcjpwYXNz");
        verify(chain).doFilter(basic, response);
    }

    @Test
    @DisplayName("Без заголовков запрос анонимный")
    void noHeadersAnonymous() throws Exception {
        filter.doFilter(request, response, chain);
        assertThat(auth()).isNull();
        verify(tokens, never()).isValid(any());
        verify(chain).doFilter(request, response);
    }
}
