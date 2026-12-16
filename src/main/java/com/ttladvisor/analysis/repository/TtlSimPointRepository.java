package com.ttladvisor.analysis.repository;

import com.ttladvisor.analysis.domain.entity.TtlSimPoint;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface TtlSimPointRepository extends JpaRepository<TtlSimPoint, Long> {

    List<TtlSimPoint> findByEndpointResultIdOrderByTtlSecAsc(Long endpointResultId);

    /** 캐시 추천 엔드포인트를 추천 TTL로 설정했을 때 아끼는 백엔드 시간의 합 */
    @Query("""
            select coalesce(sum(p.savedBackendMs), 0) from TtlSimPoint p
            where p.endpointResult.analysis.id = :analysisId and p.ttlSec = p.endpointResult.recommendedTtlSec
            """)
    long sumSavedAtRecommendedTtl(@Param("analysisId") Long analysisId);
}
