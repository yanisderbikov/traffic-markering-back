package ru.trafficmarkering.service.user.impl;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.profile.CreatorProfile;
import ru.trafficmarkering.model.profile.CustomerProfile;
import ru.trafficmarkering.model.wallet.Wallet;
import ru.trafficmarkering.repository.GetterCreatorProfile;
import ru.trafficmarkering.repository.GetterCustomerProfile;
import ru.trafficmarkering.repository.GetterWallet;
import ru.trafficmarkering.repository.SaverCreatorProfile;
import ru.trafficmarkering.repository.SaverCustomerProfile;
import ru.trafficmarkering.repository.SaverWallet;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class AccountProvisioningServiceImplTest {

    private GetterCreatorProfile creatorProfiles;
    private SaverCreatorProfile creatorSaver;
    private GetterCustomerProfile customerProfiles;
    private SaverCustomerProfile customerSaver;
    private GetterWallet wallets;
    private SaverWallet walletSaver;
    private AccountProvisioningServiceImpl service;

    @BeforeEach
    void setUp() {
        creatorProfiles = mock(GetterCreatorProfile.class);
        creatorSaver = mock(SaverCreatorProfile.class);
        customerProfiles = mock(GetterCustomerProfile.class);
        customerSaver = mock(SaverCustomerProfile.class);
        wallets = mock(GetterWallet.class);
        walletSaver = mock(SaverWallet.class);
        service = new AccountProvisioningServiceImpl(creatorProfiles, creatorSaver, customerProfiles, customerSaver,
                wallets, walletSaver);
        when(creatorProfiles.getByUserId(any())).thenReturn(Optional.empty());
        when(customerProfiles.getByUserId(any())).thenReturn(Optional.empty());
        when(wallets.getByUserId(any())).thenReturn(Optional.empty());
    }

    @Test
    @DisplayName("Креатору сразу заводятся профиль и кошелёк")
    void creatorGetsProfileAndWallet() {
        User user = User.builder().id(1L).role(Role.CREATOR).build();

        service.provision(user);

        ArgumentCaptor<CreatorProfile> profile = ArgumentCaptor.forClass(CreatorProfile.class);
        verify(creatorSaver).save(profile.capture());
        assertThat(profile.getValue().getUser()).isSameAs(user);
        verify(walletSaver).createIfAbsent(1L);
        verifyNoInteractions(customerSaver);
    }

    @Test
    @DisplayName("Заказчику — профиль заказчика и кошелёк")
    void customerGetsProfileAndWallet() {
        User user = User.builder().id(2L).role(Role.CUSTOMER).build();

        service.provision(user);

        ArgumentCaptor<CustomerProfile> profile = ArgumentCaptor.forClass(CustomerProfile.class);
        verify(customerSaver).save(profile.capture());
        assertThat(profile.getValue().getUser()).isSameAs(user);
        verify(walletSaver).createIfAbsent(2L);
        verifyNoInteractions(creatorSaver);
    }

    @Test
    @DisplayName("Повторный вызов ничего не дублирует")
    void idempotent() {
        when(creatorProfiles.getByUserId(1L)).thenReturn(Optional.of(new CreatorProfile()));
        when(customerProfiles.getByUserId(2L)).thenReturn(Optional.of(new CustomerProfile()));
        when(wallets.getByUserId(any())).thenReturn(Optional.of(new Wallet()));

        service.provision(User.builder().id(1L).role(Role.CREATOR).build());
        service.provision(User.builder().id(2L).role(Role.CUSTOMER).build());

        verify(creatorSaver, never()).save(any());
        verify(customerSaver, never()).save(any());
        verify(walletSaver, never()).createIfAbsent(any());
    }

    @Test
    @DisplayName("Служебным ролям и учётке без роли ничего не заводится")
    void staffAndRoleless() {
        service.provision(User.builder().id(3L).role(Role.ADMIN).build());
        service.provision(User.builder().id(4L).build());

        verifyNoInteractions(creatorSaver, customerSaver, walletSaver);
    }
}
