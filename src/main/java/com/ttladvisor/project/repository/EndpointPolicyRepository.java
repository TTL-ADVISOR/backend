package com.ttladvisor.project.repository;

import com.ttladvisor.project.domain.entity.EndpointPolicy;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EndpointPolicyRepository extends JpaRepository<EndpointPolicy, Long> {

    /** 저장한 순서(= 요청 배열 순서)대로 돌려준다. */
    List<EndpointPolicy> findByProjectIdOrderByIdAsc(Long projectId);

    /**
     * 프로젝트의 정책을 DELETE 한 문장으로 지운다. 파생 delete 메서드는 행을 먼저 읽어 하나씩 지운다.
     * 바로 뒤에 같은 (method, pattern)을 다시 넣으므로, 유니크 키에 막히지 않게 insert 전에 실행되어야 한다.
     */
    @Modifying(flushAutomatically = true)
    @Query("delete from EndpointPolicy p where p.project.id = :projectId")
    int deleteByProjectId(@Param("projectId") Long projectId);
}
