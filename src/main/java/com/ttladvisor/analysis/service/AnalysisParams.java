package com.ttladvisor.analysis.service;

import java.time.Duration;
import java.util.List;

/**
 * 분석 하나에 실제로 적용한 파라미터. {@code analysis.params}에 JSON으로 저장하고 분석은 이 값만 쓴다
 * (분석 중·후에 정책이 바뀌어도 영향이 없다). API 4-3의 {@code params}도 이 형식이다.
 */
public record AnalysisParams(List<Integer> candidateTtlsSec, List<Integer> excludedTtlsSec,
                             Integer defaultMaxStalenessSec, double maxStaleRate, double kneeRatio,
                             long minRequestCount, double minHitRate, boolean invalidateOnWrite,
                             List<Policy> policies) {

    public static final List<Integer> DEFAULT_TTLS =
            List.of(1, 5, 10, 30, 60, 120, 300, 600, 1800, 3600, 21600, 86400);

    /** 실행 시점의 엔드포인트 정책 하나 */
    public record Policy(String method, String pattern, Integer maxStalenessSec, boolean isCustomPattern) {
    }

    /** 로그 기간의 절반을 넘는 TTL은 효과를 알 수 없어 뺀다 (DESIGN.md 5장). 오름차순을 유지한다 */
    public static Split splitByDuration(List<Integer> ttlsSec, Duration logDuration) {
        long halfMillis = logDuration.toMillis() / 2;
        return new Split(ttlsSec.stream().filter(ttl -> ttl * 1000L <= halfMillis).toList(),
                ttlsSec.stream().filter(ttl -> ttl * 1000L > halfMillis).toList());
    }

    public record Split(List<Integer> included, List<Integer> excluded) {
    }

    public TtlRecommender.Params recommenderParams() {
        return new TtlRecommender.Params(maxStaleRate, kneeRatio, minRequestCount, minHitRate);
    }

    /** 패턴의 허용 staleness: 정책에 값이 있으면 그 값, 없으면 분석 기본값 (둘 다 없으면 null = 제한 없음) */
    public Integer maxStalenessFor(String method, String pattern) {
        return policies.stream()
                .filter(p -> p.method().equals(method) && p.pattern().equals(pattern))
                .map(Policy::maxStalenessSec)
                .filter(java.util.Objects::nonNull)
                .findFirst()
                .orElse(defaultMaxStalenessSec);
    }
}
