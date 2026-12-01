package com.ttladvisor.project.controller;

import com.ttladvisor.global.security.AuthUser;
import com.ttladvisor.project.dto.request.EndpointPolicyRequest;
import com.ttladvisor.project.dto.response.EndpointPolicyResponse;
import com.ttladvisor.project.service.EndpointPolicyService;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/projects/{projectId}/policies")
public class EndpointPolicyController {

    private final EndpointPolicyService policyService;

    public EndpointPolicyController(EndpointPolicyService policyService) {
        this.policyService = policyService;
    }

    /** 3-1 정책 목록. */
    @GetMapping
    public List<EndpointPolicyResponse> list(@AuthenticationPrincipal AuthUser user, @PathVariable long projectId) {
        return policyService.list(user.id(), projectId).stream().map(EndpointPolicyResponse::from).toList();
    }

    /** 3-2 정책 일괄 저장 (전체 교체). */
    @PutMapping
    public List<EndpointPolicyResponse> replace(@AuthenticationPrincipal AuthUser user, @PathVariable long projectId,
                                                @RequestBody List<EndpointPolicyRequest> policies) {
        return policyService.replace(user.id(), projectId, policies).stream().map(EndpointPolicyResponse::from).toList();
    }
}
