package ru.trafficmarkering.controller;

import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import ru.trafficmarkering.service.campaign.CampaignBenchmarkService;
import ru.trafficmarkering.service.campaign.CampaignService;
import ru.trafficmarkering.service.campaign.CampaignTopicService;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Кривой запрос — это 400 с понятным текстом до сервиса, а не NullPointerException и 500 из глубины. */
class CampaignControllerValidationTest {

    private static final String URL = "/api/campaigns/7b1f2c64-1c7e-4b8a-9d4f-0a1b2c3d4e5f";

    private final CampaignService campaignService = mock(CampaignService.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new CampaignController(
                    campaignService, mock(CampaignBenchmarkService.class), mock(CampaignTopicService.class)))
            .setControllerAdvice(new ConcurrentUpdateAdvice())
            .build();

    @Test
    void nullPlatformIsBadRequest() throws Exception {
        mvc.perform(put(URL).contentType(MediaType.APPLICATION_JSON).content("{\"platforms\":[null]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Пустая площадка в списке"));
        verify(campaignService, never()).update(any(), any());
    }

    @Test
    void nullContentRateIsBadRequest() throws Exception {
        mvc.perform(put(URL).contentType(MediaType.APPLICATION_JSON).content("{\"contentRates\":[null]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Пустая тематика в списке ставок"));
        verify(campaignService, never()).update(any(), any());
    }

    @Test
    void nullMaterialIsBadRequest() throws Exception {
        mvc.perform(put(URL).contentType(MediaType.APPLICATION_JSON).content("{\"materials\":[null]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Пустой материал в списке"));
        verify(campaignService, never()).update(any(), any());
    }

    @Test
    void hugeRateIsBadRequest() throws Exception {
        mvc.perform(put(URL).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ratePerThousandKopecks\":9223372036854775807}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("Ставка — не больше 1 000 000 ₽ за 1000 просмотров"));
        verify(campaignService, never()).update(any(), any());
    }
}
