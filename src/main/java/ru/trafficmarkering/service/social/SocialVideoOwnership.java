package ru.trafficmarkering.service.social;

import ru.trafficmarkering.model.User;
import ru.trafficmarkering.model.application.Platform;

public interface SocialVideoOwnership {

    /**
     * Проверяет, что ролик выложен с одного из привязанных аккаунтов креатора; иначе отказ.
     * Под флагом ScrapeCreators — по автору ролика. В режиме OAuth сверяется только YouTube:
     * его статистика читается по ключу приложения у любого ролика, а TikTok и Instagram
     * по токену креатора чужие ролики не отдают.
     */
    void requireOwnedBy(User creator, Platform platform, String videoUrl);
}
