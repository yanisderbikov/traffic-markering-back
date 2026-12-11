package ru.trafficmarkering.service.profile.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.profile.CreatorProfileDTO;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.profile.CreatorProfile;
import ru.trafficmarkering.repository.GetterCreatorProfile;
import ru.trafficmarkering.repository.SaverCreatorProfile;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.auth.CurrentUserService;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Карточка креатора для других и чтение своего профиля */
class CreatorProfilePublicCardTest {

    private GetterCreatorProfile profiles;
    private SaverCreatorProfile saver;
    private CurrentUserService currentUser;
    private UserRepository users;
    private CreatorProfileServiceImpl service;
    private final User creator = User.builder().id(7L).name("Аня").role(Role.CREATOR).build();

    @BeforeEach
    void setUp() {
        profiles = mock(GetterCreatorProfile.class);
        saver = mock(SaverCreatorProfile.class);
        currentUser = mock(CurrentUserService.class);
        users = mock(UserRepository.class);
        service = new CreatorProfileServiceImpl(profiles, saver, currentUser, users);
        when(saver.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    private static void assertNotFound(Runnable call) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(ResponseStatusException.class, e -> {
            assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
            assertThat(e.getReason()).isEqualTo("Креатор не найден");
        });
    }

    @Test
    @DisplayName("Свой профиль: есть — отдаём, нет — заводим")
    void getOwnProfile() {
        when(currentUser.require(Role.CREATOR)).thenReturn(creator);
        when(profiles.getByUserId(7L)).thenReturn(Optional.of(CreatorProfile.builder().bio("Снимаю").build()));
        assertThat(service.get().bio()).isEqualTo("Снимаю");
        verify(saver, never()).save(any());

        when(profiles.getByUserId(7L)).thenReturn(Optional.empty());
        CreatorProfileDTO created = service.get();
        assertThat(created.name()).isEqualTo("Аня");
        verify(saver).save(any(CreatorProfile.class));
    }

    @Test
    @DisplayName("Публичная карточка: только креатор, иначе 404")
    void publicCardOnlyForCreators() {
        assertNotFound(() -> service.getPublicByUserId(null));
        when(users.findById(1L)).thenReturn(Optional.empty());
        assertNotFound(() -> service.getPublicByUserId(1L));
        when(users.findById(2L)).thenReturn(Optional.of(User.builder().id(2L).role(Role.CUSTOMER).build()));
        assertNotFound(() -> service.getPublicByUserId(2L));
    }

    @Test
    @DisplayName("Публичная карточка без профиля — пустая, но с именем; в базу ничего не пишется")
    void publicCardWithoutProfile() {
        when(users.findById(7L)).thenReturn(Optional.of(creator));
        when(profiles.getByUserId(7L)).thenReturn(Optional.empty());

        CreatorProfileDTO dto = service.getPublicByUserId(7L);

        assertThat(dto.userId()).isEqualTo(7L);
        assertThat(dto.name()).isEqualTo("Аня");
        assertThat(dto.bio()).isNull();
        verify(saver, never()).save(any());
    }

    @Test
    @DisplayName("Публичная карточка с профилем")
    void publicCardWithProfile() {
        when(users.findById(7L)).thenReturn(Optional.of(creator));
        when(profiles.getByUserId(7L)).thenReturn(Optional.of(CreatorProfile.builder().displayName("anya")
                .tiktok("anya.tt").build()));

        CreatorProfileDTO dto = service.getPublicByUserId(7L);

        assertThat(dto.displayName()).isEqualTo("anya");
        assertThat(dto.tiktok()).isEqualTo("anya.tt");
    }
}
