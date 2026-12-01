package com.ttladvisor.project.dto.response;

import com.ttladvisor.project.domain.entity.EndpointPolicy;

/** 3-1 정책 목록, 3-2 저장 응답의 원소. */
public record EndpointPolicyResponse(Long id, String method, String pattern, Integer maxStalenessSec,
                                     boolean isCustomPattern) {

    public static EndpointPolicyResponse from(EndpointPolicy policy) {
        return new EndpointPolicyResponse(policy.getId(), policy.getMethod(), policy.getPattern(),
                policy.getMaxStalenessSec(), policy.isCustomPattern());
    }
}
