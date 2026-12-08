package ru.trafficmarkering.dto.campaign;

import jakarta.validation.constraints.NotNull;

/** Кому передать объявление: id пользователя из списка супер-админа */
public record CampaignTransferRequestDTO(
        @NotNull(message = "Не указан получатель") Long userId
) {
}
