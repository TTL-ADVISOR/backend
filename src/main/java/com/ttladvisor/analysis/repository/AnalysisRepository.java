package com.ttladvisor.analysis.repository;

import com.ttladvisor.analysis.domain.entity.Analysis;
import com.ttladvisor.analysis.domain.enums.AnalysisStatus;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AnalysisRepository extends JpaRepository<Analysis, Long> {

    boolean existsByUploadProjectIdAndStatusIn(Long projectId, Collection<AnalysisStatus> statuses);

    /** 다른 사용자의 분석은 없는 것과 같이 빈 값 (404). */
    @Query("select a from Analysis a where a.id = :id and a.upload.project.ownerId = :ownerId")
    Optional<Analysis> findOwned(@Param("id") Long id, @Param("ownerId") Long ownerId);

    List<Analysis> findByUploadIdOrderByCreatedAtDescIdDesc(Long uploadId);

    @Query("select a.id from Analysis a where a.status in :statuses")
    List<Long> findIdsByStatusIn(@Param("statuses") Collection<AnalysisStatus> statuses);
}
