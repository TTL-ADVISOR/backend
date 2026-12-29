package com.ttladvisor.analysis.repository;

import com.ttladvisor.analysis.domain.entity.EndpointExplanation;
import java.time.Instant;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EndpointExplanationRepository extends JpaRepository<EndpointExplanation, Long> {

    Optional<EndpointExplanation> findByEndpointResultId(Long endpointResultId);

    /** 사용자가 {@code since} 뒤에 만든 설명 수 (사용자별 한도) */
    @Query("""
            select count(e) from EndpointExplanation e
            where e.endpointResult.analysis.upload.project.ownerId = :ownerId and e.createdAt > :since
            """)
    long countByOwnerSince(@Param("ownerId") Long ownerId, @Param("since") Instant since);
}
