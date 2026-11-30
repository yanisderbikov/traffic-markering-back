package ru.trafficmarkering.service.moderation;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import ru.trafficmarkering.config.ModerationProperties;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.ApplicationStatus;
import ru.trafficmarkering.model.application.Platform;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.moderation.ModerationAssignment;
import ru.trafficmarkering.model.moderation.ModerationAssignment.Status;
import ru.trafficmarkering.model.moderation.Moderator;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.ModerationAssignmentRepository;
import ru.trafficmarkering.repository.ModeratorRepository;
import ru.trafficmarkering.service.application.ApplicationService;
import ru.trafficmarkering.service.studio.telegram.TelegramClient;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Решение менеджера из бота: на любой исход — ответ, а не тишина и не перетёртый итог */
class ModerationQueueDecideTest {

    private static final long TELEGRAM_ID = 77L;
    private static final long ASSIGNMENT_ID = 5L;

    private final ModerationTelegram telegram = mock(ModerationTelegram.class);
    private final TelegramClient client = mock(TelegramClient.class);
    private final ModeratorRepository moderators = mock(ModeratorRepository.class);
    private final ModerationAssignmentRepository assignments = mock(ModerationAssignmentRepository.class);
    private final GetterApplication applications = mock(GetterApplication.class);
    private final ApplicationService applicationService = mock(ApplicationService.class);
    private final PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
    private final UUID applicationId = UUID.randomUUID();
    private ModerationQueue queue;
    private Moderator moderator;

    @BeforeEach
    void setUp() {
        when(telegram.client()).thenReturn(client);
        when(txManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        queue = new ModerationQueue(new ModerationProperties(), telegram, mock(ModerationVideoFetcher.class), moderators,
                assignments, applications, applicationService, new TransactionTemplate(txManager));
        moderator = Moderator.builder().id(1L).username("ivan_moder").telegramId(TELEGRAM_ID).chatId(TELEGRAM_ID)
                .utcOffset("+03:00").workFrom(0).workTo(0).build();
    }

    @AfterEach
    void tearDown() {
        queue.stop();
    }

    private ModerationAssignment assignment(Status status, UUID application) {
        Instant now = Instant.now();
        return ModerationAssignment.builder().id(ASSIGNMENT_ID).applicationId(application).applicationPublicId("A1B2C3D4")
                .moderator(moderator).status(status).chatId(TELEGRAM_ID).messageId(100L).withVideo(true)
                .assignedAt(now.minus(Duration.ofMinutes(40))).expiresAt(now.minus(Duration.ofMinutes(1))).build();
    }

    private Application application(String title, String requirements) {
        Campaign campaign = Campaign.builder().title(title).description(requirements).build();
        User creator = User.builder().id(2L).username("tg:5").name("Аня").role(Role.CREATOR).build();
        return Application.builder().id(applicationId).publicId("A1B2C3D4").campaign(campaign).creator(creator)
                .platform(Platform.TIKTOK).videoUrl("https://www.tiktok.com/@anya/video/1234567890123456789")
                .status(ApplicationStatus.PENDING).build();
    }

    @Test
    void failedSaveIsAnsweredAndCardKeepsButtons() {
        ModerationAssignment active = assignment(Status.ACTIVE, applicationId);
        when(assignments.lockById(ASSIGNMENT_ID)).thenReturn(Optional.of(active));
        doThrow(new RuntimeException("Database exception")).when(applicationService)
                .moderateByManager(eq(applicationId), any(), any());

        ModerationQueue.Outcome outcome = queue.decide(ASSIGNMENT_ID, TELEGRAM_ID, ApplicationStatus.APPROVED, null);

        assertThat(outcome.done()).isFalse();
        assertThat(outcome.toast()).contains("ещё раз");
        assertThat(active.getStatus()).isEqualTo(Status.ACTIVE);
        verify(txManager).rollback(any());
        verify(client, never()).editCaption(anyLong(), anyLong(), anyString(), any());
    }

    @Test
    void withdrawnApplicationClosesAssignmentWithoutDecision() {
        ModerationAssignment orphan = assignment(Status.ACTIVE, null);
        when(assignments.lockById(ASSIGNMENT_ID)).thenReturn(Optional.of(orphan));

        ModerationQueue.Outcome outcome = queue.decide(ASSIGNMENT_ID, TELEGRAM_ID, ApplicationStatus.APPROVED, null);

        assertThat(outcome.done()).isFalse();
        assertThat(outcome.toast()).contains("отозвал");
        assertThat(orphan.getStatus()).isEqualTo(Status.CANCELLED);
        assertThat(orphan.getDecision()).isNull();
        verify(applicationService, never()).moderateByManager(any(), any(), any());
        verify(client).deleteMessage(TELEGRAM_ID, 100L);
    }

    @Test
    void telegramFailureAfterCommitStillAnswers() {
        when(assignments.lockById(ASSIGNMENT_ID)).thenReturn(Optional.of(assignment(Status.ACTIVE, applicationId)));
        when(applications.getById(applicationId)).thenReturn(Optional.of(application("Кроссовки", "Покажите логотип")));
        when(client.editCaption(anyLong(), anyLong(), anyString(), any())).thenThrow(new RuntimeException("connection reset"));

        ModerationQueue.Outcome outcome = queue.decide(ASSIGNMENT_ID, TELEGRAM_ID, ApplicationStatus.APPROVED, null);

        assertThat(outcome.done()).isTrue();
        assertThat(outcome.toast()).isEqualTo("Принято");
    }

    @Test
    void longCustomReasonIsCutToFitVideoCaption() {
        ModerationAssignment active = assignment(Status.ACTIVE, applicationId);
        when(assignments.lockById(ASSIGNMENT_ID)).thenReturn(Optional.of(active));
        when(applications.getById(applicationId))
                .thenReturn(Optional.of(application("Большая кампания ".repeat(6), "Требование к ролику. ".repeat(60))));
        when(client.editCaption(anyLong(), anyLong(), anyString(), any())).thenReturn(true);
        String reason = "Звук плохой, логотипа не видно, ссылки в описании нет. ".repeat(10).substring(0, ModerationBot.REASON_MAX);

        ModerationQueue.Outcome outcome = queue.decide(ASSIGNMENT_ID, TELEGRAM_ID, ApplicationStatus.REJECTED, reason);

        assertThat(outcome.done()).isTrue();
        ArgumentCaptor<String> caption = ArgumentCaptor.forClass(String.class);
        verify(client).editCaption(eq(TELEGRAM_ID), eq(100L), caption.capture(), isNull());
        assertThat(ModerationCard.visibleLength(caption.getValue())).isLessThanOrEqualTo(ModerationCard.CAPTION_LIMIT);
        assertThat(caption.getValue()).contains("Отклонено").contains("Звук плохой").endsWith("…");
        verify(client, never()).editMarkup(anyLong(), anyLong(), any());
        // в журнал причина уходит целиком
        assertThat(active.getReason()).isEqualTo(reason);
    }

    @Test
    void decisionReadsAssignmentUnderRowLock() {
        when(assignments.lockById(ASSIGNMENT_ID)).thenReturn(Optional.of(assignment(Status.DECIDED, applicationId)));

        ModerationQueue.Outcome outcome = queue.decide(ASSIGNMENT_ID, TELEGRAM_ID, ApplicationStatus.APPROVED, null);

        assertThat(outcome.toast()).isEqualTo("Заявка уже закрыта");
        verify(assignments, never()).findById(any());
        verify(applicationService, never()).moderateByManager(any(), any(), any());
    }

    @Test
    void decisionLocksApplicationBeforeAssignmentLikeDeletionDoes() {
        when(assignments.findApplicationId(ASSIGNMENT_ID)).thenReturn(Optional.of(applicationId));
        when(assignments.lockById(ASSIGNMENT_ID)).thenReturn(Optional.of(assignment(Status.ACTIVE, applicationId)));
        when(applications.getById(applicationId)).thenReturn(Optional.of(application("Кроссовки", null)));

        assertThat(queue.decide(ASSIGNMENT_ID, TELEGRAM_ID, ApplicationStatus.APPROVED, null).done()).isTrue();

        var order = inOrder(applications, assignments, applicationService);
        order.verify(applications).getByIdForUpdate(applicationId);
        order.verify(assignments).lockById(ASSIGNMENT_ID);
        order.verify(applicationService).moderateByManager(eq(applicationId), any(), any());
    }

    @Test
    void dispatcherDoesNotExpireAssignmentDecidedMeanwhile() {
        when(telegram.enabled()).thenReturn(true);
        // диспетчер увидел заявку активной и просроченной, но менеджер успел нажать «Принять»
        ModerationAssignment seen = assignment(Status.ACTIVE, applicationId);
        ModerationAssignment decided = assignment(Status.DECIDED, applicationId);
        decided.setDecision(ApplicationStatus.APPROVED);
        when(assignments.findByStatus(Status.ACTIVE)).thenReturn(List.of(seen));
        when(assignments.findById(ASSIGNMENT_ID)).thenReturn(Optional.of(seen));
        when(assignments.lockById(ASSIGNMENT_ID)).thenReturn(Optional.of(decided));

        queue.tick();

        assertThat(decided.getStatus()).isEqualTo(Status.DECIDED);
        assertThat(decided.getDecision()).isEqualTo(ApplicationStatus.APPROVED);
        assertThat(moderator.getMissedInRow()).isZero();
        verify(client, never()).deleteMessage(anyLong(), anyLong());
        verify(client, never()).sendMessage(anyLong(), anyString(), any(), any());
    }

    @Test
    void dispatcherLooksUpVideoByModeratorTelegramSoOwnVideoIsSkipped() {
        when(moderators.findById(1L)).thenReturn(Optional.of(moderator));
        when(assignments.lockNextApplication(1L, TELEGRAM_ID)).thenReturn(Optional.empty());

        assertThat(queue.claim(1L, Instant.now())).isEmpty();

        // по Telegram ID запрос отсекает ролики креатора — того же человека
        verify(assignments).lockNextApplication(1L, TELEGRAM_ID);
    }

    @Test
    void moderatorWithoutTelegramIdGetsNoVideo() {
        moderator.setTelegramId(null);
        when(moderators.findById(1L)).thenReturn(Optional.of(moderator));

        assertThat(queue.claim(1L, Instant.now())).isEmpty();

        verify(assignments, never()).lockNextApplication(anyLong(), anyLong());
    }
}
