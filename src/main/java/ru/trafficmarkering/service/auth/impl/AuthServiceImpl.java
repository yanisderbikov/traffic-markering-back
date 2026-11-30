package ru.trafficmarkering.service.auth.impl;

import lombok.RequiredArgsConstructor;
import lombok.extern.log4j.Log4j2;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.CurrentUserDTO;
import ru.trafficmarkering.dto.auth.AuthResponseDTO;
import ru.trafficmarkering.dto.auth.RegisterRequestDTO;
import ru.trafficmarkering.model.CabinetTab;
import ru.trafficmarkering.model.LoginCode;
import ru.trafficmarkering.model.Role;
import ru.trafficmarkering.model.User;
import ru.trafficmarkering.repository.LoginCodeStore;
import ru.trafficmarkering.repository.UserRepository;
import ru.trafficmarkering.service.auth.AuthService;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.storage.FileStorage;
import ru.trafficmarkering.service.auth.JwtTokenService;
import ru.trafficmarkering.service.auth.telegram.TelegramIdentity;
import ru.trafficmarkering.service.email.EmailService;
import ru.trafficmarkering.service.email.EmailTemplate;
import ru.trafficmarkering.service.partner.PartnerService;
import ru.trafficmarkering.service.user.AccountProvisioningService;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.Set;

@Service
@RequiredArgsConstructor
@Log4j2
class AuthServiceImpl implements AuthService {

    private static final Duration CODE_TTL = Duration.ofMinutes(10);
    private static final Duration RESEND_COOLDOWN = Duration.ofSeconds(30);
    private static final Duration ISSUE_WINDOW = Duration.ofHours(1);
    /**
     * Общий потолок писем на почту со всех адресов: каждый код даёт ещё MAX_ATTEMPTS попыток.
     * Квоту хозяина почты держит лимит по адресу клиента (AuthRateLimiter), этот — запас против
     * распределённого перебора и почтовой бомбардировки, поэтому он выше
     */
    static final int MAX_CODES_PER_EMAIL = 20;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository userRepository;
    private final LoginCodeStore loginCodeStore;
    private final EmailService emailService;
    private final JwtTokenService jwtTokenService;
    private final CurrentUserService currentUserService;
    private final AccountProvisioningService accountProvisioningService;
    private final PartnerService partnerService;
    private final FileStorage fileStorage;
    private final AuthRateLimiter rateLimiter;

    @Override
    @Transactional
    public void register(RegisterRequestDTO request) {
        Role role = request.getRole();
        if (role == null || !Role.selfRegistrable().contains(role)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Роль должна быть CUSTOMER (заказчик) или CREATOR (креатор)");
        }
        String email = User.normalizeEmail(request.getEmail());
        String name = request.getName().trim();

        User user = userRepository.findByUsername(email).orElse(null);
        if (user != null && user.getVerifiedAt() != null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Пользователь с такой почтой уже зарегистрирован. Войдите по коду.");
        }
        if (user != null && !Role.selfRegistrable().contains(user.getRole())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Эта почта закреплена за служебной учётной записью. Войдите по коду.");
        }
        if (user == null) {
            user = User.builder().username(email).build();
        }
        user.setName(name);
        user.setRole(role);
        user.setReferredBy(role == Role.CUSTOMER
                ? partnerService.findByCode(request.getReferralCode()).orElse(null)
                : null);
        User saved = userRepository.save(user);
        accountProvisioningService.provision(saved);

        sendCode(email);
    }

    @Override
    @Transactional
    public void requestCode(String rawEmail) {
        String email = User.normalizeEmail(rawEmail);
        if (!userRepository.existsByUsername(email)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND,
                    "Аккаунт с этой почтой не найден. Зарегистрируйтесь.");
        }
        sendCode(email);
    }

    // Без общей транзакции намеренно: попытка списывается в REQUIRES_NEW, и внутри внешней транзакции
    // каждый запрос держал бы два соединения — пачка параллельных переборов выбрала бы весь пул.
    // Шаги и так атомарны по одному: попытка, погашение кода, отметка о подтверждении почты
    @Override
    public AuthResponseDTO verify(String rawEmail, String rawCode) {
        String email = User.normalizeEmail(rawEmail);
        String code = rawCode == null ? "" : rawCode.trim();

        consumeCode(email, code);

        User user = userRepository.findByUsername(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND,
                        "Аккаунт с этой почтой не найден. Зарегистрируйтесь."));
        if (user.getVerifiedAt() == null) {
            user.setVerifiedAt(Instant.now());
            user = userRepository.save(user);
        }

        return issue(user);
    }

    @Override
    @Transactional
    public void requestEmailLink(String rawEmail) {
        User user = currentUserService.require();
        String email = User.normalizeEmail(rawEmail);
        checkEmailFree(user, email);
        sendCode(email);
    }

    // Без общей транзакции — по той же причине, что и verify
    @Override
    public AuthResponseDTO confirmEmailLink(String rawEmail, String rawCode) {
        User user = currentUserService.require();
        String email = User.normalizeEmail(rawEmail);
        checkEmailFree(user, email);
        consumeCode(email, rawCode == null ? "" : rawCode.trim());
        user.setUsername(email);
        user = userRepository.save(user);
        log.info("К учётке {} добавлена почта, вход теперь и по почте", user.getId());
        return issue(user);
    }

    /** Почту можно добавить только учётке из Telegram и только свободную — иначе две учётки на одну почту */
    private void checkEmailFree(User user, String email) {
        if (!TelegramIdentity.telegramOnly(user)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "У этой учётки уже есть почта.");
        }
        if (email.startsWith(TelegramIdentity.LOGIN_PREFIX) || userRepository.existsByUsername(email)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Эта почта уже зарегистрирована в Offer. Войдите по ней и привяжите Telegram в «Видео-студии».");
        }
    }

    private AuthResponseDTO issue(User user) {
        String token = jwtTokenService.createToken(user.getUsername(), user.getRole(), user.getName());
        return new AuthResponseDTO(token, user.getRole().name(),
                TelegramIdentity.telegramOnly(user) ? null : user.getUsername(), user.getName());
    }

    @Override
    @Transactional(readOnly = true)
    public CurrentUserDTO me() {
        User user = currentUserService.require();
        return CurrentUserDTO.from(user, tabsOf(user), fileStorage.presignedUrl(user.getAvatarKey()));
    }

    private void consumeCode(String email, String code) {
        // Неудачный ввод считается и по адресу клиента: попытки кода общие, и без этого посторонний,
        // зная почту, сжигал бы их хозяину. Слот берём до похода в базу — заблокированный адрес не тратит
        // попытки кода; любой исход, кроме входа, остаётся в лимите, иначе «код не найден» был бы
        // бесплатным способом узнать, что хозяину пришёл новый код
        AuthRateLimiter.Permit failure = rateLimiter.acquireVerifyFailure(email);
        LoginCode loginCode = loginCodeStore.getLatestActive(email)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "Код не найден. Запросите новый."));

        if (loginCode.isExpired()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Код истёк. Запросите новый.");
        }
        // Попытку списываем до сравнения и при любом исходе: иначе параллельные запросы прочитали бы
        // один и тот же счётчик и перебирали код сверх лимита. Сущность в памяти не трогаем —
        // её сохранение перезаписало бы счётчик устаревшим значением
        if (!loginCodeStore.reserveAttempt(loginCode.getId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Слишком много попыток. Запросите новый код.");
        }
        if (!MessageDigest.isEqual(loginCode.getCode().getBytes(StandardCharsets.UTF_8),
                code.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Неверный код. Проверьте письмо.");
        }
        if (!loginCodeStore.markUsed(loginCode.getId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Код уже использован. Запросите новый.");
        }
        failure.release();
    }

    private Set<CabinetTab> tabsOf(User user) {
        Set<CabinetTab> tabs = EnumSet.noneOf(CabinetTab.class);
        tabs.addAll(user.getRole().tabs());
        if (partnerService.isPartner(user)) {
            tabs.add(CabinetTab.REFERRAL);
        }
        return tabs;
    }

    private void sendCode(String email) {
        // Сначала лимиты по адресу клиента: они в памяти, и отбитый запрос не берёт блокировку почты
        AuthRateLimiter.Permit permit = rateLimiter.acquireCode(email);
        try {
            issueCode(email);
        } catch (RuntimeException e) {
            // Письмо не ушло — в квоту адреса не идёт
            permit.release();
            throw e;
        }
    }

    private void issueCode(String email) {
        // Выпуск кода на одну почту — строго по одному до конца транзакции: без блокировки параллельный залп
        // читал кулдаун и счётчик писем до чьего-либо коммита и проходил обе проверки. Не ждём, а отвечаем 429:
        // письмо уходит синхронно, и очередь ждущих держала бы соединения пула
        if (!loginCodeStore.tryLockIssue(email)) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Код уже отправляется. Проверьте почту или запросите новый через 30 секунд.");
        }
        var existing = loginCodeStore.getLatestActive(email);
        if (existing.isPresent() && !existing.get().isExpired()
                && existing.get().getCreatedAt() != null
                && existing.get().getCreatedAt().isAfter(Instant.now().minus(RESEND_COOLDOWN))) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Код уже отправлен. Проверьте почту или запросите новый через 30 секунд.");
        }
        if (loginCodeStore.countIssuedSince(email, Instant.now().minus(ISSUE_WINDOW)) >= MAX_CODES_PER_EMAIL) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "Код на эту почту уже отправляли " + MAX_CODES_PER_EMAIL + " раз за час. "
                            + "Проверьте папку «Спам» или попробуйте позже.");
        }

        String code = String.format("%06d", RANDOM.nextInt(1_000_000));
        loginCodeStore.invalidateAll(email);
        loginCodeStore.save(LoginCode.builder()
                .email(email)
                .code(code)
                .expiresAt(Instant.now().plus(CODE_TTL))
                .build());

        emailService.sendEmail(email, "Код для входа: " + code, EmailTemplate.getLoginCodeEmail(code));
        log.info("Код входа отправлен на {}", email);
    }
}
