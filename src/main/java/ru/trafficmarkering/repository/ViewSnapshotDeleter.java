package ru.trafficmarkering.repository;

import java.util.UUID;

public interface ViewSnapshotDeleter {
    void deleteByApplicationId(UUID applicationId);
}
