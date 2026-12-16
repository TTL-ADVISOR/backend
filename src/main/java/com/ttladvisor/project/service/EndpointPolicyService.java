package com.ttladvisor.project.service;

import com.ttladvisor.project.domain.entity.EndpointPolicy;
import com.ttladvisor.project.domain.entity.Project;
import com.ttladvisor.project.dto.request.EndpointPolicyRequest;
import com.ttladvisor.project.repository.EndpointPolicyRepository;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 엔드포인트 정책 (docs/API.md 3장). 프로젝트 소유자만 보고 바꿀 수 있다. */
@Service
public class EndpointPolicyService {

    private final ProjectService projectService;
    private final EndpointPolicyRepository policies;

    public EndpointPolicyService(ProjectService projectService, EndpointPolicyRepository policies) {
        this.projectService = projectService;
        this.policies = policies;
    }

    @Transactional(readOnly = true)
    public List<EndpointPolicy> list(long ownerId, long projectId) {
        projectService.checkOwner(ownerId, projectId);
        return policies.findByProjectIdOrderByIdAsc(projectId);
    }

    /**
     * 프로젝트의 정책 전체를 요청 배열로 교체한다. 결과는 요청 순서 그대로다.
     *
     * <p>소유자 확인을 검증보다 먼저 한다: 남의 프로젝트에 틀린 값을 보내도 400이 아니라 404여서,
     * 프로젝트가 있는지 드러나지 않는다. 프로젝트 행을 잠가 같은 프로젝트의 동시 저장은 하나씩 처리된다
     * (나중에 끝난 요청의 목록이 남는다).
     */
    @Transactional
    public List<EndpointPolicy> replace(long ownerId, long projectId, List<EndpointPolicyRequest> requests) {
        Project project = projectService.lockOwned(ownerId, projectId);
        EndpointPolicyValidator.validate(requests);

        policies.deleteByProjectId(projectId);
        return policies.saveAll(requests.stream()
                .map(r -> new EndpointPolicy(project, r.method(), r.pattern(), r.maxStalenessSec(), r.isCustomPattern()))
                .toList());
    }
}
