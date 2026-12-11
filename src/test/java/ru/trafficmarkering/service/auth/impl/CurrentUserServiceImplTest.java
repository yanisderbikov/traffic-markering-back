package ru.trafficmarkering.service.auth.impl;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.repository.UserRepository;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CurrentUserServiceImplTest {

    private UserRepository users;
    private CurrentUserServiceImpl service;

    @BeforeEach
    void setUp() {
        SecurityContextHolder.clearContext();
        users = mock(UserRepository.class);
        service = new CurrentUserServiceImpl(users);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    private static void login(String username) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(username, null,
                List.of(new SimpleGrantedAuthority("ROLE_X"))));
    }

    private static void assertStatus(Runnable call, HttpStatus status, String reason) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ResponseStatusException.class, e -> {
            assertThat(e.getStatusCode()).isEqualTo(status);
            assertThat(e.getReason()).isEqualTo(reason);
        });
    }

    @Test
    @DisplayName("Анонимный запрос — 401 «Требуется вход»")
    void anonymousIsUnauthorized() {
        assertThat(service.isAuthenticated()).isFalse();
        assertStatus(service::require, HttpStatus.UNAUTHORIZED, "Требуется вход");

        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken("key", "anonymousUser",
                List.of(new SimpleGrantedAuthority("ROLE_ANONYMOUS"))));
        assertThat(service.isAuthenticated()).isFalse();

        UsernamePasswordAuthenticationToken unauthenticated = new UsernamePasswordAuthenticationToken("a@x.ru", null);
        SecurityContextHolder.getContext().setAuthentication(unauthenticated);
        assertThat(service.isAuthenticated()).isFalse();
    }

    @Test
    @DisplayName("Учётка из токена найдена — возвращается она")
    void returnsUserFromToken() {
        User user = User.builder().id(1L).username("a@x.ru").role(Role.CUSTOMER).build();
        when(users.findByUsername("a@x.ru")).thenReturn(Optional.of(user));
        login("a@x.ru");

        assertThat(service.isAuthenticated()).isTrue();
        assertThat(service.require()).isSameAs(user);
        assertThat(service.require(Role.CUSTOMER)).isSameAs(user);
    }

    @Test
    @DisplayName("Сервисный токен или удалённая учётка — 401 с просьбой войти заново")
    void missingUserIsUnauthorized() {
        when(users.findByUsername("service")).thenReturn(Optional.empty());
        login("service");

        assertStatus(service::require, HttpStatus.UNAUTHORIZED, "Учётная запись из токена не найдена, войдите заново");
    }

    @Test
    @DisplayName("Не та роль — 403; админ проходит проверку на креатора")
    void roleCheck() {
        User customer = User.builder().id(1L).username("a@x.ru").role(Role.CUSTOMER).build();
        when(users.findByUsername("a@x.ru")).thenReturn(Optional.of(customer));
        login("a@x.ru");
        assertStatus(() -> service.require(Role.CREATOR), HttpStatus.FORBIDDEN, "Раздел доступен только для роли CREATOR");

        User admin = User.builder().id(2L).username("admin@x.ru").role(Role.ADMIN).build();
        when(users.findByUsername("admin@x.ru")).thenReturn(Optional.of(admin));
        login("admin@x.ru");
        assertThat(service.require(Role.CREATOR)).isSameAs(admin);
    }
}
