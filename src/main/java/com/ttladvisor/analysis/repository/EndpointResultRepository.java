package com.ttladvisor.analysis.repository;

import com.ttladvisor.analysis.domain.entity.EndpointResult;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface EndpointResultRepository extends JpaRepository<EndpointResult, Long> {

    List<EndpointResult> findByAnalysisIdOrderByRequestCountDescPatternAsc(Long analysisId);

    Optional<EndpointResult> findByIdAndAnalysisId(Long id, Long analysisId);
}
