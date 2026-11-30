package ru.trafficmarkering.dto.wallet;

import io.swagger.v3.oas.annotations.media.Schema;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.wallet.Transfer;
import ru.trafficmarkering.model.wallet.WalletTransaction;
import ru.trafficmarkering.model.wallet.WalletTransactionType;

@Schema(description = "Строка списка операций: суть, откуда → куда и статус; подробности — отдельной ручкой по publicId")
public record OperationRowDTO(
        @Schema(description = "Публичный номер операции для ссылок", example = "K7Q2M9XA") String publicId,
        @Schema(description = "Тип: TOP_UP, WITHDRAWAL, ALLOCATION, RELEASE, EARNING, PAYOUT, REFERRAL_REWARD") String type,
        @Schema(description = "Что за операция", example = "Начисление за просмотры") String title,
        @Schema(description = "Уточнение: объявление или комментарий; может быть null") String subtitle,
        @Schema(description = "Сумма в копейках со знаком относительно кошелька") Long amountKopecks,
        @Schema(description = "Статус: DONE, PENDING, SENT, CONFIRMED, REJECTED, CANCELLED") String status,
        String statusDescription,
        @Schema(description = "Чей кошелёк") String ownerName,
        @Schema(description = "Откуда ушли деньги") FlowPointDTO source,
        @Schema(description = "Куда пришли деньги") FlowPointDTO destination,
        @Schema(description = "Финансист, который взял заявку в работу, отправил или отклонил перевод; "
                + "у выплаты в PENDING заполненное поле значит «в работе у …» — креатор её уже не отменит; "
                + "null — никто") String processedByName,
        String createdAt
) {
    public static OperationRowDTO from(WalletTransaction transaction, Transfer transfer) {
        var campaign = transaction.getCampaign();
        User owner = transaction.getWallet() != null ? transaction.getWallet().getUser() : null;
        MoneyFlowDTO flow = MoneyFlowDTO.of(transaction, transfer);
        String subtitle = campaign != null ? campaign.getTitle()
                : transaction.getType() == WalletTransactionType.PAYOUT ? null : transaction.getComment();
        return new OperationRowDTO(
                transaction.getPublicId(),
                transaction.getType() != null ? transaction.getType().name() : null,
                transaction.getType() != null ? transaction.getType().getDescription() : null,
                subtitle,
                transaction.getAmountKopecks(),
                transaction.getStatus() != null ? transaction.getStatus().name() : null,
                transaction.getStatus() != null ? transaction.getStatus().getDescription() : null,
                owner != null ? owner.getName() : null,
                flow.source(),
                flow.destination(),
                transfer != null && transfer.getProcessedBy() != null ? transfer.getProcessedBy().getName() : null,
                transaction.getCreatedAt() != null ? transaction.getCreatedAt().toString() : null);
    }
}
