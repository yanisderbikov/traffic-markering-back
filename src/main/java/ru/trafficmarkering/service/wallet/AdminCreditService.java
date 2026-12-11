package ru.trafficmarkering.service.wallet;

import ru.trafficmarkering.dto.wallet.AdminCreditRequestDTO;
import ru.trafficmarkering.dto.wallet.AdminCreditStatusDTO;
import ru.trafficmarkering.dto.wallet.OperationDetailDTO;

/** Ручное зачисление на кошелёк супер-админом: для тестов на dev, в проде выключено флагом. */
public interface AdminCreditService {

    AdminCreditStatusDTO status();

    OperationDetailDTO credit(Long userId, AdminCreditRequestDTO request);
}
