package ru.trafficmarkering.service.moderation;

import ru.trafficmarkering.model.application.Application;
import ru.trafficmarkering.model.application.ApplicationStatus;
import ru.trafficmarkering.model.application.Placement;
import ru.trafficmarkering.model.application.PlacementCheck;
import ru.trafficmarkering.model.application.PlacementKind;
import ru.trafficmarkering.model.application.PlacementState;
import ru.trafficmarkering.model.campaign.Campaign;
import ru.trafficmarkering.model.fraud.FraudStatus;
import ru.trafficmarkering.util.MoneyUtil;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static ru.trafficmarkering.service.studio.telegram.TelegramClient.button;
import static ru.trafficmarkering.service.studio.telegram.TelegramClient.escape;
import static ru.trafficmarkering.service.studio.telegram.TelegramClient.keyboard;

/**
 * Карточка ролика в боте модерации. Подпись к видео в Telegram — не больше 1024 символов,
 * поэтому требования кампании обрезаются.
 */
final class ModerationCard {

    static final int CAPTION_LIMIT = 1024;
    private static final int REQUIREMENTS_LIMIT = 380;
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("HH:mm");

    /** Причины отказа одной кнопкой; креатор видит текст причины */
    static final List<String> REASONS = List.of(
            "Нет рекламной интеграции",
            "Не соответствует требованиям кампании",
            "Ролик недоступен или удалён",
            "Ролик выложен не с аккаунта креатора",
            "Низкое качество ролика",
            "Запрещённый контент");

    /** Отметки менеджера по ссылкам под роликом, по символу на надбавку в порядке {@link PlacementKind#VIDEO_LINKS} */
    static final char NOT_CLAIMED = '-';
    static final char UNMARKED = '?';
    static final char FOUND = 'y';
    static final char ABSENT = 'n';

    private static final int PROMO_URL_SHOWN = 90;
    private static final int COMMENT_URL_MAX = 400;

    /** Ссылка под роликом, которую отметил креатор: ставка надбавки, состояние и что нашла автопроверка */
    record VideoLink(PlacementKind kind, long bonusKopecks, PlacementState state, PlacementCheck check,
                     String checkDetail, String commentUrl) {

        /** С чего начинается отметка менеджера: найденное автопроверкой уже отмечено, остальное — ждёт его */
        char initialMark() {
            if (!state.selected() || state == PlacementState.EARNED) {
                return NOT_CLAIMED;
            }
            if (state == PlacementState.VERIFIED || check == PlacementCheck.FOUND) {
                return FOUND;
            }
            return state == PlacementState.REJECTED ? ABSENT : UNMARKED;
        }
    }

    /** Всё, что нужно для подписи, — снимается в транзакции, дальше работаем без JPA */
    record Data(String publicId, String campaignTitle, String requirements, String creatorName, String platform,
                String videoUrl, String contentTopic, Long rateKopecks, FraudStatus fraudStatus, int fraudScore,
                String promoUrl, List<VideoLink> videoLinks) {

        Data {
            videoLinks = videoLinks != null ? videoLinks : List.of();
        }

        Data(String publicId, String campaignTitle, String requirements, String creatorName, String platform,
             String videoUrl, String contentTopic, Long rateKopecks, FraudStatus fraudStatus, int fraudScore) {
            this(publicId, campaignTitle, requirements, creatorName, platform, videoUrl, contentTopic, rateKopecks,
                    fraudStatus, fraudScore, null, List.of());
        }

        static Data of(Application application) {
            Campaign campaign = application.getCampaign();
            List<VideoLink> links = new ArrayList<>();
            for (PlacementKind kind : PlacementKind.VIDEO_LINKS) {
                Placement placement = application.placement(kind);
                if (placement.state().selected()) {
                    links.add(new VideoLink(kind, application.rateParts().bonus(kind), placement.state(),
                            placement.getCheckState(), placement.getCheckDetail(), placement.getProofUrl()));
                }
            }
            return new Data(application.getPublicId(), campaign.getTitle(), campaign.getDescription(),
                    application.getCreator().getName(),
                    application.getPlatform() != null ? application.getPlatform().getDescription() : null,
                    application.getVideoUrl(), application.getContentTopic(),
                    application.rateFor(campaign), application.fraudStatus(), application.fraudScoreValue(),
                    campaign.getPromoUrl(), List.copyOf(links));
        }

        /** Отметки, с которых начинается карточка: по символу на каждую ссылку под роликом */
        String initialMarks() {
            StringBuilder marks = new StringBuilder();
            for (PlacementKind kind : PlacementKind.VIDEO_LINKS) {
                marks.append(videoLinks().stream()
                        .filter(link -> link.kind() == kind)
                        .findFirst()
                        .map(VideoLink::initialMark)
                        .orElse(NOT_CLAIMED));
            }
            return marks.toString();
        }
    }

    private ModerationCard() {
    }

    static String text(Data data, Instant expiresAt, ZoneOffset offset, boolean videoAttached) {
        StringBuilder head = new StringBuilder();
        head.append("🎬 <b>Ролик на модерацию</b> · <code>").append(escape(data.publicId())).append("</code>\n");
        head.append("Кампания: <b>").append(escape(data.campaignTitle())).append("</b>\n");
        head.append("Креатор: ").append(escape(data.creatorName()));
        if (data.platform() != null) {
            head.append(" · ").append(escape(data.platform()));
        }
        head.append('\n');
        if (data.contentTopic() != null || (data.rateKopecks() != null && data.rateKopecks() > 0)) {
            List<String> parts = new ArrayList<>();
            if (data.contentTopic() != null) {
                parts.add("Тематика: " + escape(data.contentTopic()));
            }
            if (data.rateKopecks() != null && data.rateKopecks() > 0) {
                parts.add(MoneyUtil.formatRubles(data.rateKopecks()) + " за 1000");
            }
            head.append(String.join(" · ", parts)).append('\n');
        }
        appendVideoLinks(head, data);
        if (data.fraudStatus() != null && data.fraudStatus() != FraudStatus.CLEAN && data.fraudStatus() != FraudStatus.VERIFIED) {
            head.append("⚠️ Антифрод: ").append(escape(data.fraudStatus().getDescription()))
                    .append(" (").append(data.fraudScore()).append(")\n");
        }
        if (data.videoUrl() != null) {
            head.append("<a href=\"").append(escape(data.videoUrl()).replace("\"", "&quot;")).append("\">")
                    .append(videoAttached ? "Ролик на площадке" : "▶️ Открыть ролик").append("</a>");
            if (!videoAttached) {
                head.append(" — видео не удалось загрузить в Telegram");
            }
            head.append('\n');
        }

        String footer = "\n⏳ Ответьте до " + TIME.format(expiresAt.atOffset(offset))
                + " — потом заявка уйдёт другому менеджеру.";
        String requirements = requirements(data.requirements(), head.length() + footer.length());
        return head + requirements + footer;
    }

    /**
     * Ссылки под роликом, которые отметил креатор: какую ссылку искать, сколько стоит надбавка и что нашла
     * автопроверка. Менеджер отвечает кнопками «есть / нет» под карточкой.
     */
    private static void appendVideoLinks(StringBuilder head, Data data) {
        if (data.videoLinks().isEmpty()) {
            return;
        }
        String promoUrl = data.promoUrl() != null ? data.promoUrl() : "";
        if (promoUrl.length() > PROMO_URL_SHOWN) {
            promoUrl = promoUrl.substring(0, PROMO_URL_SHOWN) + "…";
        }
        head.append("🔗 Креатор отметил рекламную ссылку <code>").append(escape(promoUrl)).append("</code>:\n");
        for (VideoLink link : data.videoLinks()) {
            head.append("• ").append(link.kind() == PlacementKind.DESCRIPTION ? "в описании ролика" : "в комментарии");
            if (link.bonusKopecks() > 0) {
                head.append(" (+").append(MoneyUtil.formatRubles(link.bonusKopecks())).append(" за 1000)");
            }
            head.append(" — ").append(linkStatus(link)).append('\n');
        }
    }

    private static String linkStatus(VideoLink link) {
        String status = switch (link.state()) {
            case VERIFIED -> link.check() == PlacementCheck.FOUND ? "✅ автопроверка нашла" : "✅ подтверждена";
            case EARNED -> "✅ засчитана";
            case REJECTED -> "❌ не подтверждена";
            default -> link.kind() == PlacementKind.DESCRIPTION
                    ? (link.check() == PlacementCheck.MISSING ? "⚠️ автопроверка не нашла, посмотрите описание"
                    : "проверьте описание")
                    : "проверьте комментарии";
        };
        if (link.kind() == PlacementKind.COMMENT && link.commentUrl() != null
                && link.commentUrl().length() <= COMMENT_URL_MAX && link.state() == PlacementState.PENDING) {
            status += " (<a href=\"" + escape(link.commentUrl()).replace("\"", "&quot;") + "\">комментарий</a>)";
        }
        return status;
    }

    /** Требования влезают в остаток лимита подписи; считаем по сырому тексту — сущности HTML не в счёт */
    private static String requirements(String raw, int used) {
        if (raw == null || raw.isBlank()) {
            return "";
        }
        int room = Math.min(REQUIREMENTS_LIMIT, CAPTION_LIMIT - used - 40);
        if (room < 60) {
            return "";
        }
        String text = raw.strip().replaceAll("\\s+", " ");
        if (text.length() > room) {
            text = text.substring(0, room).strip() + "…";
        }
        return "\nТребования: <i>" + escape(text) + "</i>\n";
    }

    /** Итог под карточкой после решения или снятия */
    static String closed(String text, String verdict) {
        String body = text;
        int deadline = body.lastIndexOf("\n⏳ ");
        if (deadline >= 0) {
            body = body.substring(0, deadline);
        }
        return body + "\n\n" + verdict;
    }

    static String verdict(ApplicationStatus decision, String reason) {
        if (decision == ApplicationStatus.APPROVED) {
            return "✅ <b>Принято</b>";
        }
        return "❌ <b>Отклонено</b>" + (reason != null ? ": " + escape(reason) : "");
    }

    static Map<String, Object> decisionKeyboard(long assignmentId) {
        return decisionKeyboard(assignmentId, null);
    }

    /**
     * Кнопки карточки. Если креатор отметил ссылки под роликом, над «Принять» — по кнопке на каждую: нажатие
     * переключает «есть / нет», а сами отметки едут в данных кнопок, поэтому их не надо хранить в базе.
     *
     * @param marks отметки по {@link PlacementKind#VIDEO_LINKS}; null — ссылок под роликом нет
     */
    static Map<String, Object> decisionKeyboard(long assignmentId, String marks) {
        List<List<Map<String, Object>>> rows = new ArrayList<>();
        String suffix = "";
        if (hasClaims(marks)) {
            suffix = ":" + marks;
            for (int i = 0; i < PlacementKind.VIDEO_LINKS.size(); i++) {
                if (marks.charAt(i) != NOT_CLAIMED) {
                    rows.add(List.of(button(markLabel(PlacementKind.VIDEO_LINKS.get(i), marks.charAt(i)),
                            "pm:" + assignmentId + ":" + toggle(marks, i))));
                }
            }
        }
        rows.add(List.of(
                button("✅ Принять", "ok:" + assignmentId + suffix),
                button("❌ Отклонить", "no:" + assignmentId + suffix)));
        return keyboard(rows);
    }

    static Map<String, Object> reasonsKeyboard(long assignmentId) {
        return reasonsKeyboard(assignmentId, null);
    }

    static Map<String, Object> reasonsKeyboard(long assignmentId, String marks) {
        List<List<Map<String, Object>>> rows = new ArrayList<>();
        for (int i = 0; i < REASONS.size(); i++) {
            rows.add(List.of(button(REASONS.get(i), "rj:" + assignmentId + ":" + i)));
        }
        rows.add(List.of(button("✍️ Своя причина", "rt:" + assignmentId)));
        rows.add(List.of(button("↩️ Назад", "bk:" + assignmentId + (hasClaims(marks) ? ":" + marks : ""))));
        return keyboard(rows);
    }

    /** Отметки из данных кнопки; кривые или от старой карточки — null, будто ссылок под роликом нет */
    static String parseMarks(String value) {
        if (value == null || value.length() != PlacementKind.VIDEO_LINKS.size()) {
            return null;
        }
        for (char mark : value.toCharArray()) {
            if (mark != NOT_CLAIMED && mark != UNMARKED && mark != FOUND && mark != ABSENT) {
                return null;
            }
        }
        return value;
    }

    static boolean hasClaims(String marks) {
        return marks != null && marks.chars().anyMatch(mark -> mark != NOT_CLAIMED);
    }

    /** Все отмеченные креатором ссылки менеджер проверил: «есть» или «нет» */
    static boolean allMarked(String marks) {
        return marks == null || marks.indexOf(UNMARKED) < 0;
    }

    /** Решения менеджера для сервиса: true — ссылка на месте, false — её нет */
    static Map<PlacementKind, Boolean> decisions(String marks) {
        Map<PlacementKind, Boolean> decisions = new EnumMap<>(PlacementKind.class);
        if (marks == null) {
            return decisions;
        }
        for (int i = 0; i < PlacementKind.VIDEO_LINKS.size(); i++) {
            char mark = marks.charAt(i);
            if (mark == FOUND || mark == ABSENT) {
                decisions.put(PlacementKind.VIDEO_LINKS.get(i), mark == FOUND);
            }
        }
        return decisions;
    }

    /** «не отмечено» → «есть» → «нет» → «есть» … */
    static String toggle(String marks, int index) {
        char[] chars = marks.toCharArray();
        chars[index] = chars[index] == FOUND ? ABSENT : FOUND;
        return new String(chars);
    }

    private static String markLabel(PlacementKind kind, char mark) {
        boolean description = kind == PlacementKind.DESCRIPTION;
        return switch (mark) {
            case FOUND -> description ? "✅ Ссылка в описании есть" : "✅ Ссылка в комментарии есть";
            case ABSENT -> description ? "❌ Ссылки в описании нет" : "❌ Ссылки в комментарии нет";
            default -> description ? "❔ Есть ли ссылка в описании?" : "❔ Есть ли ссылка в комментарии?";
        };
    }
}
