package com.ttladvisor.project.service;

import com.ttladvisor.global.error.ApiException;
import com.ttladvisor.global.error.ErrorCode;
import com.ttladvisor.project.dto.request.EndpointPolicyRequest;
import com.ttladvisor.upload.service.PathNormalizer;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 3-2 정책 일괄 저장 요청을 검사한다 (docs/API.md 3-2).
 * 틀린 값을 모두 모아 400 {@code INVALID_REQUEST} 하나로 돌려준다. {@code details} 키는 {@code [i].필드}이고,
 * 배열 전체에 대한 오류만 {@code policies} 키를 쓴다. 프론트는 키의 인덱스로 어느 행인지 찾는다.
 */
final class EndpointPolicyValidator {

    static final int MAX_POLICIES = 200;
    static final String SUPPORTED_METHOD = "GET";

    /** 검사를 통과한 패턴의 변수 구간. 이름을 지우면 같은 경로와 맞는 패턴끼리 같은 문자열이 된다. */
    private static final Pattern VARIABLE = Pattern.compile("(?<=/):[A-Za-z0-9_]+");

    private EndpointPolicyValidator() {
    }

    static void validate(List<EndpointPolicyRequest> policies) {
        if (policies.size() > MAX_POLICIES) {
            throw invalid(Map.of("policies", "정책은 " + MAX_POLICIES + "개까지 저장할 수 있습니다."));
        }

        Map<String, Object> details = new LinkedHashMap<>();
        Set<String> seen = new HashSet<>();
        Set<String> customShapes = new HashSet<>();
        for (int i = 0; i < policies.size(); i++) {
            String at = "[" + i + "]";
            EndpointPolicyRequest policy = policies.get(i);
            if (policy == null) {
                details.put(at, "정책 값이 필요합니다.");
                continue;
            }

            boolean methodOk = checkMethod(policy.method(), at + ".method", details);
            boolean patternOk = checkPattern(policy.pattern(), at + ".pattern", details);
            if (policy.maxStalenessSec() != null && policy.maxStalenessSec() < 1) {
                details.put(at + ".maxStalenessSec", "maxStalenessSec는 1 이상이거나 null이어야 합니다.");
            }
            if (policy.isCustomPattern() == null) {
                details.put(at + ".isCustomPattern", "isCustomPattern을 입력해야 합니다.");
            }

            // 중복은 뒤에 나온 행에 표시한다
            if (methodOk && patternOk) {
                String key = policy.method() + " " + policy.pattern();
                if (!seen.add(key)) {
                    details.put(at + ".pattern", "같은 메서드와 패턴의 정책이 이미 있습니다.");
                } else if (Boolean.TRUE.equals(policy.isCustomPattern())
                        && !customShapes.add(policy.method() + " " + VARIABLE.matcher(policy.pattern()).replaceAll(":"))) {
                    // /posts/:slug와 /posts/:id는 같은 경로와 맞는다. 둘 다 두면 한쪽은 쓰이지 않는다
                    details.put(at + ".pattern", "변수 이름만 다른 커스텀 패턴이 이미 있습니다.");
                }
            }
        }
        if (!details.isEmpty()) {
            throw invalid(details);
        }
    }

    private static boolean checkMethod(String method, String key, Map<String, Object> details) {
        if (method == null || method.isEmpty()) {
            details.put(key, "method를 입력해야 합니다.");
            return false;
        }
        if (!SUPPORTED_METHOD.equals(method)) {
            details.put(key, "method는 GET만 쓸 수 있습니다 (v1은 GET만 캐시 대상).");
            return false;
        }
        return true;
    }

    private static boolean checkPattern(String pattern, String key, Map<String, Object> details) {
        try {
            PathNormalizer.validatePattern(pattern);
            return true;
        } catch (IllegalArgumentException e) {
            details.put(key, e.getMessage());
            return false;
        }
    }

    private static ApiException invalid(Map<String, Object> details) {
        return new ApiException(ErrorCode.INVALID_REQUEST, details);
    }
}
