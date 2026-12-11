package ru.trafficmarkering.service.wallet;

import ru.trafficmarkering.dto.wallet.AdminCreditRequestDTO;
import ru.trafficmarkering.dto.wallet.OperationDetailDTO;

/**
 * Ручное зачисление на кошелёк супер-админом: деньги пришли настоящие, но мимо заявки на пополнение
 * (перевод напрямую, по договорённости). К зачислению прикладывается номер транзакции и, по желанию, скриншоты;
 * комиссия не берётся.
 */
public interface AdminCreditService {

    OperationDetailDTO credit(Long userId, AdminCreditRequestDTO request);
}
