package com.ttladvisor.project.dto.request;

/**
 * 3-2 정책 일괄 저장의 배열 원소 하나.
 * 배열 안의 몇 번째 값이 틀렸는지 {@code [i].필드} 키로 알려 주려고 Bean Validation 대신
 * {@code EndpointPolicyValidator}에서 직접 검사한다.
 */
public record EndpointPolicyRequest(String method, String pattern, Integer maxStalenessSec, Boolean isCustomPattern) {
}
