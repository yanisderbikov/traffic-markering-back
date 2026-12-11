package ru.trafficmarkering.repository.impl;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import ru.trafficmarkering.service.social.SocialIntegration;

import java.lang.reflect.Constructor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * Обёртки над Spring Data, через которые ходят отклики, замеры, профили, кошельки и таски креатора:
 * любой сбой базы они превращают в RuntimeException «Database exception» с исходной причиной,
 * чтобы сервисы не зависели от исключений JPA. База здесь — заглушка, которая падает на любом вызове.
 */
class CreatorSideRepositoryWrappersTest {

    private static final String DB_DOWN = "база недоступна";

    @ParameterizedTest
    @ValueSource(classes = {ApplicationManager.class, ViewSnapshotManager.class, SocialAccountManager.class,
            CreatorProfileManager.class, CustomerProfileManager.class, TaskManager.class, WalletManager.class,
            WalletTransactionManager.class, TransferManager.class})
    void databaseFailuresAreWrapped(Class<?> wrapperClass) throws Exception {
        Object wrapper = instantiate(wrapperClass);
        int wrapped = 0;
        for (Method method : wrapperClass.getDeclaredMethods()) {
            if (!Modifier.isPublic(method.getModifiers()) || method.isSynthetic() || method.isBridge()) {
                continue;
            }
            method.setAccessible(true);
            try {
                method.invoke(wrapper, arguments(method));
            } catch (InvocationTargetException e) {
                Throwable thrown = e.getCause();
                assertThat(thrown).as(wrapperClass.getSimpleName() + "." + method.getName())
                        .isInstanceOf(RuntimeException.class)
                        .hasMessage("Database exception");
                assertThat(thrown.getCause()).hasMessage(DB_DOWN);
                wrapped++;
            }
        }
        assertThat(wrapped).as("сколько методов %s обернули сбой", wrapperClass.getSimpleName()).isPositive();
    }

    private static Object instantiate(Class<?> wrapperClass) throws Exception {
        Constructor<?> constructor = wrapperClass.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        Class<?>[] types = constructor.getParameterTypes();
        Object[] dependencies = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            dependencies[i] = types[i] == SocialIntegration.class
                    ? new SocialIntegration(false)
                    : mock(types[i], invocation -> {
                        throw new IllegalStateException(DB_DOWN);
                    });
        }
        return constructor.newInstance(dependencies);
    }

    private static Object[] arguments(Method method) {
        Class<?>[] types = method.getParameterTypes();
        Object[] args = new Object[types.length];
        for (int i = 0; i < types.length; i++) {
            args[i] = sample(types[i]);
        }
        return args;
    }

    private static Object sample(Class<?> type) {
        if (type == UUID.class) {
            return UUID.randomUUID();
        }
        if (type == Long.class || type == long.class) {
            return 1L;
        }
        if (type == Integer.class || type == int.class) {
            return 5;
        }
        if (type == Boolean.class || type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == String.class) {
            return "ABC123";
        }
        if (type == Instant.class) {
            return Instant.now();
        }
        if (type.isEnum()) {
            return type.getEnumConstants()[0];
        }
        if (Set.class.isAssignableFrom(type)) {
            return new HashSet<>(Set.of(1L));
        }
        if (Collection.class.isAssignableFrom(type) || type == List.class) {
            return new ArrayList<>(List.of(1L));
        }
        return null;
    }
}
