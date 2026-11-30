package ru.trafficmarkering.service.moderation;

import org.junit.jupiter.api.Test;
import org.springframework.data.domain.Pageable;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import ru.trafficmarkering.config.ModerationProperties;
import ru.trafficmarkering.dto.moderation.ModerationDecisionDTO;
import ru.trafficmarkering.model.application.ApplicationStatus;
import ru.trafficmarkering.model.moderation.ModerationAssignment;
import ru.trafficmarkering.model.moderation.ModerationAssignment.Status;
import ru.trafficmarkering.model.moderation.Moderator;
import ru.trafficmarkering.repository.ModerationAssignmentRepository;
import ru.trafficmarkering.repository.ModerationAssignmentRepository.DecidedApplication;
import ru.trafficmarkering.repository.ModeratorRepository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ModeratorRosterTest {

    private final ModeratorRepository moderators = mock(ModeratorRepository.class);
    private final ModerationAssignmentRepository assignments = mock(ModerationAssignmentRepository.class);
    private final ModeratorRoster roster;

    ModeratorRosterTest() {
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        when(txManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        roster = new ModeratorRoster(moderators, assignments, mock(ModerationQueue.class), mock(ModerationTelegram.class),
                new ModerationProperties(), new TransactionTemplate(txManager));
    }

    @Test
    void moderatorWhoChangedUsernameGetsBoundToNewRow() {
        Moderator old = Moderator.builder().id(1L).username("alice").enabled(false).telegramId(77L).chatId(77L).build();
        Moderator renamed = Moderator.builder().id(2L).username("alice2").build();
        when(moderators.findByTelegramId(77L)).thenReturn(Optional.of(old));
        when(moderators.findByUsername("alice2")).thenReturn(Optional.of(renamed));
        // unique(telegram_id): к моменту записи новой привязки старая строка уже должна его отпустить
        doAnswer(invocation -> {
            assertThat(old.getTelegramId()).isNull();
            assertThat(renamed.getTelegramId()).isNull();
            return null;
        }).when(moderators).flush();

        Optional<Moderator> access = roster.access(77L, "Alice2", "Алиса", 77L);

        assertThat(access).containsSame(renamed);
        assertThat(renamed.getTelegramId()).isEqualTo(77L);
        assertThat(renamed.getChatId()).isEqualTo(77L);
        assertThat(old.getTelegramId()).isNull();
        assertThat(old.isEnabled()).isFalse();
        verify(moderators).flush();
    }

    @Test
    void removedModeratorStaysLockedOut() {
        Moderator removed = Moderator.builder().id(1L).username("alice").enabled(false).telegramId(77L).build();
        when(moderators.findByTelegramId(77L)).thenReturn(Optional.of(removed));
        when(moderators.findByUsername("alice")).thenReturn(Optional.of(removed));

        assertThat(roster.access(77L, "alice", null, 77L)).isEmpty();
        assertThat(removed.getTelegramId()).isEqualTo(77L);
    }

    @Test
    void foreignBoundUsernameCannotBeTaken() {
        Moderator bound = Moderator.builder().id(3L).username("bob_moder").telegramId(55L).build();
        when(moderators.findByTelegramId(77L)).thenReturn(Optional.empty());
        when(moderators.findByUsername("bob_moder")).thenReturn(Optional.of(bound));

        assertThat(roster.access(77L, "bob_moder", null, 77L)).isEmpty();
        assertThat(bound.getTelegramId()).isEqualTo(55L);
    }

    @Test
    void decisionsJournalLoadsApplicationsInOneQuery() {
        Moderator moderator = Moderator.builder().id(1L).username("ivan_moder").build();
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        List<ModerationAssignment> rows = List.of(
                decided(1L, first, moderator), decided(2L, second, moderator), decided(3L, first, moderator),
                decided(4L, null, moderator));
        when(assignments.findClosed(eq(Status.DECIDED), any(Pageable.class))).thenReturn(rows);
        when(assignments.findDecidedApplications(anyCollection()))
                .thenReturn(List.of(row(first, "Кроссовки", "Аня"), row(second, "Кофе", "Борис")));

        List<ModerationDecisionDTO> journal = roster.decisions(null, 100);

        verify(assignments, times(1)).findDecidedApplications(anyCollection());
        assertThat(journal).extracting(ModerationDecisionDTO::campaignTitle)
                .containsExactly("Кроссовки", "Кофе", "Кроссовки", null);
        assertThat(journal).extracting(ModerationDecisionDTO::creatorName)
                .containsExactly("Аня", "Борис", "Аня", null);
        assertThat(journal.get(0).applicationStatus()).isEqualTo("APPROVED");
    }

    @Test
    void emptyJournalSkipsApplicationsQuery() {
        when(assignments.findClosed(eq(Status.DECIDED), any(Pageable.class))).thenReturn(List.of());

        assertThat(roster.decisions(null, 100)).isEmpty();
        verify(assignments, times(0)).findDecidedApplications(any(Collection.class));
    }

    private static ModerationAssignment decided(long id, UUID applicationId, Moderator moderator) {
        return ModerationAssignment.builder().id(id).applicationId(applicationId).applicationPublicId("P" + id)
                .moderator(moderator).status(Status.DECIDED).decision(ApplicationStatus.APPROVED)
                .assignedAt(Instant.now()).expiresAt(Instant.now()).closedAt(Instant.now()).build();
    }

    private static DecidedApplication row(UUID id, String campaign, String creator) {
        return new DecidedApplication() {
            @Override
            public UUID getId() {
                return id;
            }

            @Override
            public String getCampaignTitle() {
                return campaign;
            }

            @Override
            public String getCreatorName() {
                return creator;
            }

            @Override
            public String getVideoUrl() {
                return "https://www.tiktok.com/@x/video/1";
            }

            @Override
            public ApplicationStatus getStatus() {
                return ApplicationStatus.APPROVED;
            }
        };
    }
}
