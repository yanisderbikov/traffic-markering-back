package ru.trafficmarkering.repository.impl;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import ru.trafficmarkering.model.application.ApplicationViewSnapshot;

import java.util.List;
import java.util.UUID;

@Repository
interface ViewSnapshotRepo extends JpaRepository<ApplicationViewSnapshot, Long> {

    List<ApplicationViewSnapshot> findByApplicationIdOrderByCapturedAtDesc(UUID applicationId);

    @Transactional
    @Modifying(flushAutomatically = true)
    @Query("delete from ApplicationViewSnapshot s where s.application.id = :applicationId")
    int deleteByApplicationId(@Param("applicationId") UUID applicationId);
}
