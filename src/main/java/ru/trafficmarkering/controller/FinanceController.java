package ru.trafficmarkering.controller;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import ru.trafficmarkering.dto.transfer.TransferRejectRequestDTO;
import ru.trafficmarkering.dto.transfer.TransferSentRequestDTO;
import ru.trafficmarkering.dto.wallet.OperationDetailDTO;
import ru.trafficmarkering.dto.wallet.OperationRowDTO;
import ru.trafficmarkering.dto.wallet.TopUpConfirmRequestDTO;
import ru.trafficmarkering.dto.wallet.WalletDTO;
import ru.trafficmarkering.dto.wallet.WalletOperationRequestDTO;
import ru.trafficmarkering.model.wallet.WalletTransactionStatus;
import ru.trafficmarkering.model.wallet.WalletTransactionType;
import ru.trafficmarkering.service.transfer.TransferService;
import ru.trafficmarkering.service.wallet.WalletService;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/api/finance")
@RequiredArgsConstructor
@Tag(name = "Finance", description = "Кабинет менеджера финансов: кошельки заказчиков, проверка пополнений, выводы и выплаты креаторам")
public class FinanceController {

    private final WalletService walletService;
    private final TransferService transferService;

    @Operation(summary = "Кошельки заказчиков",
            description = "Все заказчики с кошельком: свободный остаток, сумма бюджетов объявлений и начислено креаторам",
            security = @SecurityRequirement(name = "Bearer"))
    @GetMapping("/customers")
    public ResponseEntity<List<WalletDTO>> financeCustomers() {
        return ResponseEntity.ok(walletService.customers());
    }

    @Operation(summary = "Кошелёк заказчика",
            description = "404 — учётки нет; 400 — у пользователя роль без кошелька",
            security = @SecurityRequirement(name = "Bearer"))
    @GetMapping("/customers/{userId}")
    public ResponseEntity<WalletDTO> financeCustomer(@PathVariable("userId") Long userId) {
        return ResponseEntity.ok(walletService.customer(userId));
    }

    @Operation(summary = "Все операции по всем кошелькам",
            description = "Одна таблица: пополнения, резервы, начисления креаторам и выводы; у каждой строки "
                    + "откуда → куда, сумма и статус. Фильтры необязательны и применяются в базе; новые сверху. "
                    + "Без limit — весь журнал, как раньше. С limit — страница не больше 2000 строк; следующая — с "
                    + "before=publicId последней полученной строки. Пришло меньше limit — дальше строк нет. "
                    + "400 — limit вне 1…2000 или операции before нет",
            security = @SecurityRequirement(name = "Bearer"))
    @GetMapping("/operations")
    public ResponseEntity<List<OperationRowDTO>> financeOperations(
            @RequestParam(value = "userId", required = false) Long userId,
            @RequestParam(value = "type", required = false) WalletTransactionType type,
            @RequestParam(value = "status", required = false) WalletTransactionStatus status,
            @RequestParam(value = "before", required = false) String before,
            @RequestParam(value = "limit", required = false) Integer limit) {
        return ResponseEntity.ok(walletService.operations(userId, type, status, before, limit));
    }

    @Operation(summary = "Операция целиком",
            description = "Любая проводка любого кошелька; для пополнения, вывода и выплаты — ещё перевод: "
                    + "адрес TRON, номер транзакции, скриншоты и комментарии",
            security = @SecurityRequirement(name = "Bearer"))
    @GetMapping("/operations/{publicId}")
    public ResponseEntity<OperationDetailDTO> financeOperation(@PathVariable("publicId") String publicId) {
        return ResponseEntity.ok(walletService.operation(publicId));
    }

    @Operation(summary = "Отклонить пополнение, вывод или выплату",
            description = "Пока операция открыта (PENDING или SENT): владелец кошелька видит причину. "
                    + "По выводу и выплате деньги возвращаются в кошелёк; по заявке на пополнение ничего не зачислялось, "
                    + "она просто закрывается. 409 — выплату в PENDING взял в работу другой финансист",
            security = @SecurityRequirement(name = "Bearer"))
    @PostMapping("/operations/{publicId}/reject")
    public ResponseEntity<OperationDetailDTO> rejectOperation(@PathVariable("publicId") String publicId,
                                                              @Valid @RequestBody TransferRejectRequestDTO request) {
        return ResponseEntity.ok(transferService.reject(publicId, request));
    }

    @Operation(summary = "Заявки заказчиков на пополнение",
            description = "Короткие строки: кто, сколько, статус; открытые (PENDING, SENT) сверху",
            security = @SecurityRequirement(name = "Bearer"))
    @GetMapping("/top-ups")
    public ResponseEntity<List<OperationRowDTO>> financeTopUps() {
        return ResponseEntity.ok(transferService.topUps());
    }

    @Operation(summary = "Подтвердить поступление по заявке на пополнение",
            description = "Пока заявка открыта (PENDING, SENT) или просрочена (EXPIRED): USDT пришли на адрес "
                    + "платформы, сумма зачисляется на баланс заказчика, заявка переходит в CONFIRMED. Тело "
                    + "необязательно: {txId} — хеш перевода, который финансист нашёл сам (или ссылка tronscan); "
                    + "без него берётся хеш из заявки, а в txId заявки сохраняется проверенный хеш. "
                    + "400 — txId не похож на хеш TRON или хеша нет вовсе при включённом "
                    + "wallet.top-up-confirm-requires-tx-id; 409 — этот хеш уже зачислен по другой заявке "
                    + "или указан в другой, ещё не проверенной (номер заявки — в сообщении)",
            security = @SecurityRequirement(name = "Bearer"))
    @PostMapping("/top-ups/{publicId}/confirm")
    public ResponseEntity<OperationDetailDTO> confirmTopUp(
            @PathVariable("publicId") String publicId,
            @Valid @RequestBody(required = false) TopUpConfirmRequestDTO request) {
        return ResponseEntity.ok(transferService.confirmTopUp(publicId, request));
    }

    @Operation(summary = "Вывести заказчику из кошелька",
            description = "Только из свободного остатка (409, если не хватает): USDT уже отправлены на адрес TRON "
                    + "заказчика, номер транзакции и скриншоты обязательны. Операция в SENT ждёт подтверждения заказчика",
            security = @SecurityRequirement(name = "Bearer"))
    @PostMapping("/customers/{userId}/withdrawal")
    public ResponseEntity<OperationDetailDTO> withdrawFromWallet(@PathVariable("userId") Long userId,
                                                                 @Valid @RequestBody WalletOperationRequestDTO request) {
        return ResponseEntity.status(HttpStatus.CREATED).body(transferService.withdraw(userId, request));
    }

    @Operation(summary = "Заявки креаторов на выплату",
            description = "Короткие строки: кто, сколько, статус; открытые (PENDING, SENT) сверху",
            security = @SecurityRequirement(name = "Bearer"))
    @GetMapping("/payouts")
    public ResponseEntity<List<OperationRowDTO>> financePayouts() {
        return ResponseEntity.ok(transferService.payouts());
    }

    @Operation(summary = "Взять выплату в работу",
            description = "Только из PENDING, до перевода USDT: финансист становится исполнителем (processedByName), "
                    + "и креатор больше не может отменить заявку и вернуть сумму в баланс. Повторный вызов тем же "
                    + "финансистом ничего не меняет; 409 — заявка не в PENDING или её уже взял другой финансист",
            security = @SecurityRequirement(name = "Bearer"))
    @PostMapping("/payouts/{publicId}/take")
    public ResponseEntity<OperationDetailDTO> takePayout(@PathVariable("publicId") String publicId) {
        return ResponseEntity.ok(transferService.takePayout(publicId));
    }

    @Operation(summary = "Отметить выплату отправленной",
            description = "Только из PENDING. Номер транзакции и скриншоты обязательны; "
                    + "заявка переходит в SENT и ждёт подтверждения креатора. Взять заявку в работу заранее "
                    + "пока не обязательно: исполнителем становится тот, кто отметил отправку. 409 — заявку "
                    + "взял в работу другой финансист",
            security = @SecurityRequirement(name = "Bearer"))
    @PostMapping("/payouts/{publicId}/sent")
    public ResponseEntity<OperationDetailDTO> markPayoutSent(@PathVariable("publicId") String publicId,
                                                             @Valid @RequestBody TransferSentRequestDTO request) {
        return ResponseEntity.ok(transferService.markPayoutSent(publicId, request));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> handleResponseStatus(ResponseStatusException e) {
        return ResponseEntity.status(e.getStatusCode())
                .body(Map.of("message", e.getReason() == null ? "Ошибка запроса" : e.getReason()));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> handleValidation(MethodArgumentNotValidException e) {
        String message = e.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getDefaultMessage())
                .distinct()
                .collect(Collectors.joining("; "));
        return ResponseEntity.badRequest()
                .body(Map.of("message", message.isBlank() ? "Некорректный запрос" : message));
    }
}
