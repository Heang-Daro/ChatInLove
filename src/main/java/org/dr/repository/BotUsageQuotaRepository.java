package org.dr.repository;

import org.dr.model.BotUsageQuota;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public interface BotUsageQuotaRepository extends JpaRepository<BotUsageQuota, String> {
    Optional<BotUsageQuota> findByBotIdAndUserIdAndPeriodKey(String botId, String userId, String periodKey);
    void deleteByUserIdAndPeriodKey(String userId, String periodKey);
}
