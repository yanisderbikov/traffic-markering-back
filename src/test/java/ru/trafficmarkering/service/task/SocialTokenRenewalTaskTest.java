package ru.trafficmarkering.service.task;

import org.junit.jupiter.api.Test;
import ru.trafficmarkering.service.social.SocialTokenService;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SocialTokenRenewalTaskTest {

    private final SocialTokenService socialTokenService = mock(SocialTokenService.class);
    private final SocialTokenRenewalTask task = new SocialTokenRenewalTask(socialTokenService);

    @Test
    void failureOfOneAccountDoesNotStopOthers() {
        UUID broken = UUID.randomUUID();
        UUID healthy = UUID.randomUUID();
        when(socialTokenService.dueForRenewal()).thenReturn(List.of(broken, healthy));
        doThrow(new RuntimeException("Database exception")).when(socialTokenService).renew(broken);

        task.process();

        verify(socialTokenService).renew(broken);
        verify(socialTokenService).renew(healthy);
    }
}
