package ru.trafficmarkering.service.campaign.impl;

import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import ru.trafficmarkering.dto.campaign.CampaignTopicCreateRequestDTO;
import ru.trafficmarkering.dto.campaign.CampaignTopicDTO;
import ru.trafficmarkering.model.campaign.CampaignTopic;
import ru.trafficmarkering.repository.GetterCampaignTopic;
import ru.trafficmarkering.repository.SaverCampaignTopic;
import ru.trafficmarkering.repository.TopicRateStats;
import ru.trafficmarkering.service.auth.CurrentUserService;
import ru.trafficmarkering.service.campaign.CampaignTopicService;
import ru.trafficmarkering.util.PublicIdGenerator;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

@Service
@RequiredArgsConstructor
class CampaignTopicServiceImpl implements CampaignTopicService {

    static final int POPULAR_LIMIT = 10;
    static final int SEARCH_LIMIT_MAX = 20;
    static final int NAME_MIN_LENGTH = 2;

    /**
     * Меньше трёх объявлений — средняя по ним не говорит о рынке и выдаёт ставку конкретного
     * конкурента; тогда показываем оценку из справочника.
     */
    static final int MIN_RATED_CAMPAIGNS = 3;

    /** Рекомендуем на 5% выше средней: такие задачи креаторы разбирают охотнее. */
    static final int RECOMMENDED_MARKUP_PERCENT = 5;

    /** Без эмодзи, ссылок и прочего мусора: тематику увидят другие заказчики в поиске. */
    private static final Pattern ALLOWED_NAME = Pattern.compile("[\\p{L}\\p{N} .,&+/()«»'\"-]+");
    private static final Pattern LETTER = Pattern.compile("\\p{L}");

    private final GetterCampaignTopic getterCampaignTopic;
    private final SaverCampaignTopic saverCampaignTopic;
    private final CurrentUserService currentUserService;

    @Override
    @Transactional(readOnly = true)
    public List<CampaignTopicDTO> getPopular() {
        return find("", POPULAR_LIMIT);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CampaignTopicDTO> search(String query, int limit) {
        String normalized = query != null ? CampaignTopic.normalize(query) : "";
        return find(normalized, Math.max(1, Math.min(limit, SEARCH_LIMIT_MAX)));
    }

    @Override
    @Transactional
    public CampaignTopicDTO create(CampaignTopicCreateRequestDTO request) {
        String name = displayName(request.getName());
        String normalized = CampaignTopic.normalize(name);
        CampaignTopic existing = getterCampaignTopic.getByNormalizedName(normalized).orElse(null);
        if (existing != null) {
            return withAverages(List.of(existing), null).getFirst();
        }
        try {
            return withAverages(List.of(saverCampaignTopic.save(CampaignTopic.builder()
                    .code(PublicIdGenerator.generateUnique(getterCampaignTopic::existsByCode))
                    .name(name)
                    .normalizedName(normalized)
                    .createdBy(currentUserService.require().getId())
                    .build())), null).getFirst();
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "Такую тематику только что добавили — найдите её поиском");
        }
    }

    @Override
    @Transactional(readOnly = true)
    public List<CampaignTopicDTO> withAverages(Collection<CampaignTopic> topics, String excludedPublicId) {
        Map<String, TopicRateStats> rates = getterCampaignTopic.getAverageRates(
                topics.stream().map(CampaignTopic::getCode).toList(), excludedPublicId);
        return topics.stream().map(topic -> toDTO(topic, rates.get(topic.getCode()))).toList();
    }

    private List<CampaignTopicDTO> find(String normalizedQuery, int limit) {
        return withAverages(getterCampaignTopic.search(normalizedQuery, limit), null);
    }

    private static CampaignTopicDTO toDTO(CampaignTopic topic, TopicRateStats rates) {
        boolean byCampaigns = rates != null && rates.campaigns() >= MIN_RATED_CAMPAIGNS;
        // Long.valueOf обязателен: с примитивом тернарник распакует null из справочника в NPE
        Long average = byCampaigns
                ? Long.valueOf(rates.averageRatePerThousandKopecks())
                : topic.getAverageRatePerThousandKopecks();
        return new CampaignTopicDTO(topic.getCode(), topic.getName(), average,
                byCampaigns ? rates.campaigns() : 0L, recommended(average));
    }

    /** Средняя + 5%, до целого рубля: 200 ₽ → 210 ₽, 143 ₽ → 150,15 ₽ → 150 ₽. */
    static Long recommended(Long average) {
        if (average == null || average <= 0) {
            return null;
        }
        return Math.round(average * (100 + RECOMMENDED_MARKUP_PERCENT) / 100.0 / 100.0) * 100;
    }

    /**
     * Схлопывает пробелы и делает первую букву заглавной, чтобы «кулинария» из строки поиска
     * встала в один ряд с базовыми тематиками. «iPhone» и «eSports» не трогаем: вторая буква
     * заглавная — значит, регистр выбран намеренно.
     */
    private String displayName(String raw) {
        String name = raw == null ? "" : raw.strip().replaceAll("\\s+", " ");
        if (name.length() < NAME_MIN_LENGTH) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Название тематики — хотя бы " + NAME_MIN_LENGTH + " символа");
        }
        if (!ALLOWED_NAME.matcher(name).matches() || !LETTER.matcher(name).find()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "В названии тематики — буквы, цифры, пробелы и знаки . , - & + / ( ) « » ' \"");
        }
        if (Character.isLowerCase(name.charAt(0)) && !Character.isUpperCase(name.charAt(1))) {
            return name.substring(0, 1).toUpperCase(Locale.ROOT) + name.substring(1);
        }
        return name;
    }
}
