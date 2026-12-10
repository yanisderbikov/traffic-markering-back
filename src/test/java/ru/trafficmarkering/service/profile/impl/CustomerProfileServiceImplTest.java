package ru.trafficmarkering.service.profile.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import ru.trafficmarkering.dto.profile.CustomerProfileDTO;
import ru.trafficmarkering.dto.profile.CustomerProfileRequestDTO;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.profile.CustomerProfile;
import ru.trafficmarkering.repository.GetterCustomerProfile;
import ru.trafficmarkering.repository.SaverCustomerProfile;
import ru.trafficmarkering.service.auth.CurrentUserService;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CustomerProfileServiceImplTest {

    private GetterCustomerProfile profiles;
    private SaverCustomerProfile saver;
    private CustomerProfileServiceImpl service;
    private final User user = User.builder().id(3L).name("Босс").role(Role.CUSTOMER).build();

    @BeforeEach
    void setUp() {
        profiles = mock(GetterCustomerProfile.class);
        saver = mock(SaverCustomerProfile.class);
        CurrentUserService currentUser = mock(CurrentUserService.class);
        service = new CustomerProfileServiceImpl(profiles, saver, currentUser);
        when(currentUser.require(Role.CUSTOMER)).thenReturn(user);
        when(saver.save(any())).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    @DisplayName("Профиль отдаётся с именем и id из учётки")
    void getExisting() {
        CustomerProfile profile = CustomerProfile.builder().user(user).company("ООО Ромашка")
                .updatedAt(Instant.parse("2026-12-01T09:00:00Z")).build();
        when(profiles.getByUserId(3L)).thenReturn(Optional.of(profile));

        CustomerProfileDTO dto = service.get();

        assertThat(dto.userId()).isEqualTo(3L);
        assertThat(dto.name()).isEqualTo("Босс");
        assertThat(dto.company()).isEqualTo("ООО Ромашка");
        assertThat(dto.updatedAt()).isEqualTo("2026-12-01T09:00:00Z");
        verify(saver, never()).save(any());
    }

    @Test
    @DisplayName("Нет профиля у старой учётки — заводится на лету")
    void getCreatesMissingProfile() {
        when(profiles.getByUserId(3L)).thenReturn(Optional.empty());

        CustomerProfileDTO dto = service.get();

        verify(saver).save(any(CustomerProfile.class));
        assertThat(dto.company()).isNull();
        assertThat(dto.name()).isEqualTo("Босс");
    }

    @Test
    @DisplayName("Обновление обрезает пробелы, пустые поля становятся null")
    void updateTrimsAndClears() {
        CustomerProfile profile = CustomerProfile.builder().user(user).company("Старое").website("old.ru").build();
        when(profiles.getByUserId(3L)).thenReturn(Optional.of(profile));

        CustomerProfileDTO dto = service.update(CustomerProfileRequestDTO.builder()
                .company("  Новая  ").about("   ").telegram(" @boss ").website(null).build());

        assertThat(profile.getCompany()).isEqualTo("Новая");
        assertThat(profile.getAbout()).isNull();
        assertThat(profile.getTelegram()).isEqualTo("@boss");
        assertThat(profile.getWebsite()).isNull();
        assertThat(dto.company()).isEqualTo("Новая");
        verify(saver, times(1)).save(profile);
    }
}
