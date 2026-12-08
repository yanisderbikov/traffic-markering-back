package ru.trafficmarkering.repository.impl;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import ru.trafficmarkering.model.campaign.CampaignTopic;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

@Repository
interface CampaignTopicRepo extends JpaRepository<CampaignTopic, String> {

    Optional<CampaignTopic> findByNormalizedName(String normalizedName);

    /**
     * Популярность — число запущенных объявлений: черновики не считаем, иначе тематика
     * попадала бы в топ просто оттого, что её выбрали и бросили. При равенстве базовые идут
     * раньше добавленных заказчиками, в порядке position. Снятые базовые не предлагаем.
     * В LIKE экранируем «!»: обратный слеш Hibernate в нативных запросах путает с кавычкой.
     */
    @Query(value = "select t.* from campaign_topic t "
            + "left join campaign c on c.topic = t.code and c.status not in ('DRAFT', 'AWAITING_BUDGET') "
            + "where not t.archived and t.normalized_name like :contains escape '!' "
            + "group by t.code "
            + "order by t.normalized_name like :prefix escape '!' desc, count(c.id) desc, "
            + "t.position nulls last, t.created_at, t.name "
            + "limit :limit", nativeQuery = true)
    List<CampaignTopic> search(@Param("contains") String contains,
                               @Param("prefix") String prefix,
                               @Param("limit") int limit);

    /**
     * Сколько ставят другие заказчики: у объявления с несколькими тематиками берём ставку строки
     * этой тематики, у объявления с одной — общую ставку. Черновики не считаем, своё объявление
     * исключаем по public_id (пустая строка — исключать нечего).
     */
    @Query(value = "select r.code as code, avg(r.rate) as \"averageRate\", count(*) as campaigns from ("
            + "select cr.topic_code as code, cr.rate_per_thousand_kopecks as rate from campaign_content_rate cr "
            + "join campaign c on c.id = cr.campaign_id "
            + "where c.status not in ('DRAFT', 'AWAITING_BUDGET') and c.public_id <> :publicId and cr.topic_code in (:codes) "
            + "union all "
            + "select c.topic as code, c.rate_per_thousand_kopecks as rate from campaign c "
            + "where c.status not in ('DRAFT', 'AWAITING_BUDGET') and c.public_id <> :publicId and c.topic in (:codes) "
            + "and c.rate_per_thousand_kopecks > 0 "
            + "and not exists (select 1 from campaign_content_rate cr where cr.campaign_id = c.id)"
            + ") r group by r.code", nativeQuery = true)
    List<CampaignTopicRateRow> averageRates(@Param("codes") Collection<String> codes,
                                            @Param("publicId") String excludedPublicId);
}
