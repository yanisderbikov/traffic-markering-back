package ru.trafficmarkering.service.moderation;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.config.ModerationProperties;
import ru.trafficmarkering.dto.moderation.ModerationDecisionDTO;
import ru.trafficmarkering.dto.moderation.ModeratorDTO;
import ru.trafficmarkering.dto.moderation.ModeratorsDTO;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.ApplicationStatus;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.moderation.ModerationAssignment;
import ru.trafficmarkering.model.moderation.ModerationAssignment.Status;
import ru.trafficmarkering.model.moderation.Moderator;
import ru.trafficmarkering.repository.GetterApplication;
import ru.trafficmarkering.repository.ModerationAssignmentRepository;
import ru.trafficmarkering.repository.ModerationAssignmentRepository.ModeratorTally;
import ru.trafficmarkering.repository.ModeratorRepository;
import ru.trafficmarkering.service.studio.telegram.TelegramClient;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Список менеджеров модерации: кто в боте, их статистика и статусы */
class ModeratorRosterTest {

    private final ModeratorRepository moderators = mock(ModeratorRepository.class);
    private final ModerationAssignmentRepository assignments = mock(ModerationAssignmentRepository.class);
    private final ModerationQueue queue = mock(ModerationQueue.class);
    private final ModerationTelegram telegram = mock(ModerationTelegram.class);
    private final TelegramClient client = mock(TelegramClient.class);
    private final GetterApplication applications = mock(GetterApplication.class);
    private final ModerationProperties properties = new ModerationProperties();
    private ModeratorRoster roster;

    /** Строка группировки tallySince */
    record Tally(Long getModeratorId, Status getStatus, ApplicationStatus getDecision, long getTotal)
            implements ModeratorTally {
    }

    @BeforeEach
    void setUp() {
        when(telegram.client()).thenReturn(client);
        roster = new ModeratorRoster(moderators, assignments, queue, telegram, properties,
                new ModerationQueueTest.DirectTx(), applications);
    }

    private static Moderator moderator(long id, String username) {
        return Moderator.builder().id(id).username(username).build();
    }

    @Test
    @DisplayName("Список: счётчики решений за всё время и за сутки, текущая заявка и её срок")
    void listShowsCountersAndActiveAssignment() {
        Moderator ivan = Moderator.builder().id(1L).username("ivan_moder").telegramId(10L).chatId(10L)
                .displayName("Иван").utcOffset("+03:00").workFrom(0).workTo(0).build();
        Moderator maria = moderator(2L, "maria_check");
        Moderator oleg = moderator(3L, "oleg_qa");
        Instant until = Instant.parse("2026-12-10T12:30:00Z");
        ModerationAssignment ivanActive = ModerationAssignment.builder().moderator(ivan).applicationPublicId("AAA111")
                .messageId(5L).expiresAt(until).build();
        ModerationAssignment mariaUnsent = ModerationAssignment.builder().moderator(maria).applicationPublicId("BBB222")
                .expiresAt(until).build();
        when(assignments.findByStatus(Status.ACTIVE)).thenReturn(List.of(ivanActive, mariaUnsent));
        when(assignments.tallySince(Instant.EPOCH)).thenReturn(List.of(
                new Tally(1L, Status.DECIDED, ApplicationStatus.APPROVED, 7),
                new Tally(1L, Status.DECIDED, ApplicationStatus.REJECTED, 2),
                new Tally(1L, Status.EXPIRED, null, 3),
                new Tally(1L, Status.CANCELLED, null, 9),
                new Tally(2L, Status.FAILED, null, 1)));
        when(assignments.tallySince(argThat(since -> since != null && !since.equals(Instant.EPOCH)))).thenReturn(List.of(
                new Tally(1L, Status.DECIDED, ApplicationStatus.APPROVED, 1),
                new Tally(1L, Status.DECIDED, ApplicationStatus.REJECTED, 1),
                new Tally(1L, Status.EXPIRED, null, 4)));
        when(moderators.findAllByOrderByEnabledDescUsernameAsc()).thenReturn(List.of(ivan, maria, oleg));
        when(assignments.countWaiting()).thenReturn(6L);
        when(telegram.enabled()).thenReturn(true);
        when(telegram.username()).thenReturn("offer_moderation_bot");

        ModeratorsDTO dto = roster.list();

        assertThat(dto.botEnabled()).isTrue();
        assertThat(dto.botUsername()).isEqualTo("offer_moderation_bot");
        assertThat(dto.holdMinutes()).isEqualTo(30);
        assertThat(dto.waiting()).isEqualTo(6L);
        ModeratorDTO first = dto.moderators().get(0);
        assertThat(first.username()).isEqualTo("ivan_moder");
        assertThat(first.linked()).isTrue();
        assertThat(first.available()).isTrue();
        assertThat(first.schedule()).isEqualTo("круглосуточно (UTC+3)");
        assertThat(first.activeApplication()).isEqualTo("AAA111");
        assertThat(first.activeUntil()).isEqualTo(until);
        assertThat(first.approved()).isEqualTo(7);
        assertThat(first.rejected()).isEqualTo(2);
        assertThat(first.missed()).isEqualTo(3);
        assertThat(first.decidedLastDay()).isEqualTo(2);
        ModeratorDTO second = dto.moderators().get(1);
        assertThat(second.activeApplication()).isEqualTo("BBB222");
        assertThat(second.activeUntil()).as("карточка ещё не ушла — срока нет").isNull();
        assertThat(second.linked()).isFalse();
        assertThat(second.approved() + second.rejected() + second.missed()).isZero();
        ModeratorDTO third = dto.moderators().get(2);
        assertThat(third.activeApplication()).isNull();
        assertThat(third.schedule()).isEqualTo("часы не настроены");
    }

    @Test
    @DisplayName("Новый список: убранные выключены и их заявки сняты, вернувшиеся включены, новые заведены")
    void replaceSyncsRoster() {
        Moderator stays = moderator(1L, "ivan_moder");
        Moderator removed = moderator(2L, "maria_check");
        Moderator returning = moderator(3L, "oleg_qa");
        returning.setEnabled(false);
        returning.setMissedInRow(3);
        Moderator stillOff = moderator(4L, "old_one");
        stillOff.setEnabled(false);
        when(moderators.findAll()).thenReturn(List.of(stays, removed, returning, stillOff));
        when(moderators.findByUsername("ivan_moder")).thenReturn(Optional.of(stays));
        when(moderators.findByUsername("oleg_qa")).thenReturn(Optional.of(returning));
        when(moderators.findByUsername("new_moder")).thenReturn(Optional.empty());

        roster.replace(List.of("@ivan_moder, @oleg_qa", "t.me/new_moder"));

        assertThat(stays.isEnabled()).isTrue();
        assertThat(removed.isEnabled()).isFalse();
        assertThat(returning.isEnabled()).isTrue();
        assertThat(returning.getMissedInRow()).isZero();
        assertThat(stillOff.isEnabled()).isFalse();
        ArgumentCaptor<Moderator> created = ArgumentCaptor.forClass(Moderator.class);
        verify(moderators).save(created.capture());
        assertThat(created.getValue().getUsername()).isEqualTo("new_moder");
        assertThat(created.getValue().isEnabled()).isTrue();
        verify(queue).release(eq(2L), contains("убрали из списка"));
        verify(queue, never()).release(eq(1L), any());
        verify(queue).kick();
    }

    @Test
    @DisplayName("Мусор вместо ника и больше 500 менеджеров — 400")
    void replaceValidatesInput() {
        assertThatThrownBy(() -> roster.replace(List.of("@ok_name", "@x")))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> {
                    assertThat(e.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
                    assertThat(e.getReason()).contains("@x");
                });
        List<String> many = new ArrayList<>();
        for (int i = 0; i < 501; i++) {
            many.add("moder_" + i);
        }
        assertThatThrownBy(() -> ModeratorRoster.parse(many))
                .isInstanceOfSatisfying(ResponseStatusException.class, e -> assertThat(e.getReason()).contains("500"));
        assertThat(ModeratorRoster.parse(null)).isEmpty();
        assertThat(ModeratorRoster.parse(java.util.Arrays.asList(null, "  ", "@ivan_moder"))).containsExactly("ivan_moder");
        assertThat(ModeratorRoster.normalize(null)).isNull();
        verify(moderators, never()).findAll();
    }

    @Test
    @DisplayName("Вход в бота: первый раз по нику — Telegram ID привязывается")
    void accessBindsTelegramIdByUsername() {
        Moderator ivan = moderator(1L, "ivan_moder");
        when(moderators.findByTelegramId(10L)).thenReturn(Optional.empty());
        when(moderators.findByUsername("ivan_moder")).thenReturn(Optional.of(ivan));

        Optional<Moderator> found = roster.access(10L, "Ivan_Moder", "  Иван Петров ", 500L);

        assertThat(found).containsSame(ivan);
        assertThat(ivan.getTelegramId()).isEqualTo(10L);
        assertThat(ivan.getChatId()).isEqualTo(500L);
        assertThat(ivan.getDisplayName()).isEqualTo("Иван Петров");
        assertThat(ivan.getLastSeenAt()).isNotNull();
    }

    @Test
    @DisplayName("Вход в бота: по Telegram ID, даже если ник сменился; пустое имя не затирает прежнее")
    void accessByTelegramId() {
        Moderator ivan = moderator(1L, "ivan_moder");
        ivan.setTelegramId(10L);
        ivan.setDisplayName("Иван");
        when(moderators.findByTelegramId(10L)).thenReturn(Optional.of(ivan));

        assertThat(roster.access(10L, null, " ", 501L)).containsSame(ivan);
        assertThat(ivan.getDisplayName()).isEqualTo("Иван");
        assertThat(ivan.getChatId()).isEqualTo(501L);
        assertThat(roster.access(10L, null, null, 501L)).isPresent();
    }

    @Test
    @DisplayName("Чужой ник не перехватить, выключенного и неизвестного не пускаем")
    void accessDenied() {
        Moderator bound = moderator(1L, "ivan_moder");
        bound.setTelegramId(10L);
        Moderator disabled = moderator(2L, "maria_check");
        disabled.setEnabled(false);
        when(moderators.findByTelegramId(anyLong())).thenReturn(Optional.empty());
        when(moderators.findByUsername("ivan_moder")).thenReturn(Optional.of(bound));
        when(moderators.findByUsername("maria_check")).thenReturn(Optional.of(disabled));

        assertThat(roster.access(99L, "ivan_moder", "Самозванец", 1L)).isEmpty();
        assertThat(bound.getTelegramId()).isEqualTo(10L);
        assertThat(roster.access(20L, "maria_check", null, 1L)).isEmpty();
        assertThat(disabled.getTelegramId()).isNull();
        assertThat(roster.access(30L, null, null, 1L)).isEmpty();
        assertThat(roster.access(31L, "кириллица", null, 1L)).isEmpty();
    }

    @Test
    @DisplayName("Правка менеджера сохраняется и сразу будит раздачу")
    void updateKicksQueue() {
        Moderator ivan = moderator(1L, "ivan_moder");
        when(moderators.findById(1L)).thenReturn(Optional.of(ivan));

        Moderator updated = roster.update(1L, m -> m.setPaused(true));

        assertThat(updated.isPaused()).isTrue();
        verify(queue).kick();
    }

    @Test
    @DisplayName("Статистика для /stats: принято, отклонено, пропущено и решено за сутки")
    void statsForBot() {
        when(assignments.tallySince(Instant.EPOCH)).thenReturn(List.of(
                new Tally(1L, Status.DECIDED, ApplicationStatus.APPROVED, 4),
                new Tally(1L, Status.EXPIRED, null, 1)));
        when(assignments.countByModeratorIdAndStatusInAndClosedAtGreaterThanEqual(eq(1L), eq(List.of(Status.DECIDED)), any()))
                .thenReturn(2L);

        assertThat(roster.stats(1L)).containsExactly(4, 0, 1, 2);
        assertThat(roster.stats(2L)).containsExactly(0, 0, 0, 0);
    }

    @Test
    @DisplayName("Админ выключает менеджера — пропуски обнулены, менеджеру сообщение в бота")
    void setInactiveNotifiesModerator() {
        Moderator ivan = moderator(1L, "ivan_moder");
        ivan.setChatId(500L);
        ivan.setMissedInRow(2);
        when(moderators.findByUsername("ivan_moder")).thenReturn(Optional.of(ivan));
        when(telegram.enabled()).thenReturn(true);

        roster.setActive("@Ivan_Moder", false);

        assertThat(ivan.isPaused()).isTrue();
        assertThat(ivan.getMissedInRow()).isZero();
        verify(client).sendMessage(eq(500L), contains("неактивным"), isNull(), isNull());
        verify(queue).kick();
    }

    @Test
    @DisplayName("Админ включает менеджера, даже если тот заблокировал бота")
    void setActiveSurvivesBlockedBot() {
        Moderator ivan = moderator(1L, "ivan_moder");
        ivan.setChatId(500L);
        ivan.setPaused(true);
        when(moderators.findByUsername("ivan_moder")).thenReturn(Optional.of(ivan));
        when(telegram.enabled()).thenReturn(true);
        when(client.sendMessage(anyLong(), anyString(), any(), any()))
                .thenThrow(new TelegramClient.TelegramException(403, "blocked"));

        roster.setActive("ivan_moder", true);

        assertThat(ivan.isPaused()).isFalse();
        verify(client).sendMessage(eq(500L), contains("активным"), isNull(), isNull());
    }

    @Test
    @DisplayName("Менеджер ещё не заходил в бота или бот выключен — сообщения нет")
    void setActiveWithoutChatOrBot() {
        Moderator fresh = moderator(1L, "ivan_moder");
        when(moderators.findByUsername("ivan_moder")).thenReturn(Optional.of(fresh));
        roster.setActive("ivan_moder", false);

        fresh.setChatId(500L);
        when(telegram.enabled()).thenReturn(false);
        roster.setActive("ivan_moder", true);

        verify(client, never()).sendMessage(anyLong(), anyString(), any(), any());
    }

    @Test
    @DisplayName("Менеджера нет в списке или ник кривой — 404")
    void setActiveUnknown() {
        when(moderators.findByUsername(anyString())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> roster.setActive("ghost_moder", true))
                .isInstanceOfSatisfying(ResponseStatusException.class,
                        e -> assertThat(e.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND));
        assertThatThrownBy(() -> roster.setActive("@x", true)).isInstanceOf(ResponseStatusException.class);
        assertThatThrownBy(() -> roster.setActive("@Ghost_Moder", true))
                .hasMessageContaining("Менеджера @ghost_moder нет в списке")
                .hasMessageNotContaining("@@");
        verify(queue, never()).kick();
    }

    @Test
    @DisplayName("Журнал решений: ролик, кампания, креатор и подпись менеджера; удалённый отклик — без деталей")
    void decisionsLog() {
        Moderator ivan = Moderator.builder().id(1L).username("ivan_moder").displayName("Иван").build();
        UUID id = UUID.randomUUID();
        Application application = Application.builder().id(id).publicId("AAA111")
                .campaign(Campaign.builder().title("Кампания").build())
                .creator(User.builder().name("Аня").build())
                .videoUrl("https://youtu.be/1").status(ApplicationStatus.APPROVED).build();
        Instant closed = Instant.now();
        ModerationAssignment kept = ModerationAssignment.builder().id(1L).applicationId(id).applicationPublicId("AAA111")
                .moderator(ivan).status(Status.DECIDED).decision(ApplicationStatus.APPROVED)
                .assignedAt(closed.minus(Duration.ofMinutes(3))).closedAt(closed).build();
        ModerationAssignment deleted = ModerationAssignment.builder().id(2L).applicationPublicId("BBB222")
                .moderator(ivan).status(Status.DECIDED).decision(ApplicationStatus.REJECTED).reason("Нет интеграции")
                .build();
        ModerationAssignment vanished = ModerationAssignment.builder().id(3L).applicationId(UUID.randomUUID())
                .applicationPublicId("CCC333").moderator(ivan).status(Status.DECIDED).build();
        when(assignments.findClosed(eq(Status.DECIDED), any())).thenReturn(List.of(kept, deleted, vanished));
        when(applications.getById(id)).thenReturn(Optional.of(application));

        List<ModerationDecisionDTO> log = roster.decisions(null, 1000);

        ArgumentCaptor<Pageable> page = ArgumentCaptor.forClass(Pageable.class);
        verify(assignments).findClosed(eq(Status.DECIDED), page.capture());
        assertThat(page.getValue()).isEqualTo(PageRequest.of(0, 500));
        assertThat(log).hasSize(3);
        assertThat(log.get(0).campaignTitle()).isEqualTo("Кампания");
        assertThat(log.get(0).creatorName()).isEqualTo("Аня");
        assertThat(log.get(0).applicationStatus()).isEqualTo("APPROVED");
        assertThat(log.get(0).moderatorLabel()).isEqualTo("@ivan_moder (Иван)");
        assertThat(log.get(0).decision()).isEqualTo("APPROVED");
        assertThat(log.get(0).decidedAt()).isEqualTo(closed);
        assertThat(log.get(1).campaignTitle()).isNull();
        assertThat(log.get(1).reason()).isEqualTo("Нет интеграции");
        assertThat(log.get(2).videoUrl()).isNull();
        assertThat(log.get(2).decision()).isNull();
    }

    @Test
    @DisplayName("Журнал одного менеджера: ник нормализуется, лимит не меньше 1")
    void decisionsOfOneModerator() {
        roster.decisions("@Ivan_Moder", 0);
        verify(assignments).findClosedBy(Status.DECIDED, "ivan_moder", PageRequest.of(0, 1));

        roster.decisions("  ", 10);
        verify(assignments).findClosed(Status.DECIDED, PageRequest.of(0, 10));
    }

    @Test
    @DisplayName("Сколько роликов ждёт — из очереди")
    void waiting() {
        when(assignments.countWaiting()).thenReturn(3L);
        assertThat(roster.waiting()).isEqualTo(3L);
    }
}
