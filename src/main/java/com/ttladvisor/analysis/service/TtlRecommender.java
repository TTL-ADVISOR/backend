package com.ttladvisor.analysis.service;

import com.ttladvisor.analysis.domain.enums.Verdict;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.stream.Collectors;

/**
 * 패턴 하나의 TTL별 시뮬레이션 결과로 판정과 추천 TTL, 근거 문장을 정한다 (docs/DESIGN.md 5장).
 *
 * <p>순서:
 * <ol>
 *   <li>요청이 {@code minRequestCount}보다 적거나 평가할 후보가 없으면 {@code INSUFFICIENT_DATA}</li>
 *   <li>후보를 거른다: TTL ≤ 허용 staleness(없으면 제한 없음) 그리고 staleRate ≤ {@code maxStaleRate}</li>
 *   <li>남은 후보가 없거나, 남은 후보의 최대 히트율이 {@code minHitRate}보다 낮으면 {@code DONT_CACHE}</li>
 *   <li>아니면 {@code CACHE}: 남은 후보 중 히트율이 (남은 후보의 최대 히트율 × {@code kneeRatio}) 이상인 가장 짧은 TTL</li>
 * </ol>
 * 쓰기가 많은 엔드포인트는 시뮬레이션에서 쓰기 무효화로 히트율이 낮아져 3번에서 걸러진다. 쓰기 비율은 근거 문장에만 쓴다.
 */
public final class TtlRecommender {

    /** 부동소수 비교 오차 (예: 0.9 × 0.9가 0.81보다 아주 조금 커지는 경우) */
    private static final double EPSILON = 1e-9;

    /** 분석 파라미터 중 추천에 쓰는 값 (docs/API.md 4-1) */
    public record Params(double maxStaleRate, double kneeRatio, long minRequestCount, double minHitRate) {

        public static final Params DEFAULTS = new Params(0.01, 0.9, 100, 0.1);

        public Params {
            if (maxStaleRate < 0 || maxStaleRate > 1) {
                throw new IllegalArgumentException("maxStaleRate는 0~1이어야 합니다: " + maxStaleRate);
            }
            if (kneeRatio <= 0 || kneeRatio > 1) {
                throw new IllegalArgumentException("kneeRatio는 0 초과 1 이하여야 합니다: " + kneeRatio);
            }
            if (minRequestCount < 0) {
                throw new IllegalArgumentException("minRequestCount는 0 이상이어야 합니다: " + minRequestCount);
            }
            if (minHitRate < 0 || minHitRate > 1) {
                throw new IllegalArgumentException("minHitRate는 0~1이어야 합니다: " + minHitRate);
            }
        }
    }

    /** TTL 후보 하나의 히트율·stale 비율 (0~1) */
    public record Candidate(int ttlSec, double hitRate, double staleRate) {

        public static Candidate from(TtlSimulator.Point point) {
            return new Candidate(point.ttlSec(), point.hitRate(), point.staleRate());
        }
    }

    /** 추천 결과. CACHE일 때만 ttlSec이 있다. expectedHitRate는 CACHE면 추천 TTL의 히트율, DONT_CACHE면 거른 후보의 최대 히트율 */
    public record Recommendation(Verdict verdict, Integer ttlSec, Double expectedHitRate, String reason) {
    }

    private final Params params;

    public TtlRecommender(Params params) {
        this.params = params;
    }

    /**
     * @param requestCount 캐시 대상 읽기 요청 수
     * @param writeRatio 쓰기 비율 (근거 문장에만 쓴다)
     * @param maxStalenessSec 허용 staleness(초). null이면 제한 없음
     * @param candidates TTL 오름차순 후보
     * @param excludedTtlsSec 로그 기간이 짧아 평가하지 않은 후보 (근거 문장에 남긴다)
     */
    public Recommendation recommend(long requestCount, double writeRatio, Integer maxStalenessSec,
                                    List<Candidate> candidates, List<Integer> excludedTtlsSec) {
        checkAscending(candidates);
        String excludedNote = excludedTtlsSec.isEmpty()
                ? ""
                : " · 로그 기간이 짧아 " + seconds(excludedTtlsSec) + " 후보 제외";

        if (requestCount < params.minRequestCount()) {
            return new Recommendation(Verdict.INSUFFICIENT_DATA, null, null,
                    "요청 " + requestCount + "건으로 기준 " + params.minRequestCount() + "건보다 적음" + excludedNote);
        }
        if (candidates.isEmpty()) {
            return new Recommendation(Verdict.INSUFFICIENT_DATA, null, null,
                    "로그 기간이 짧아 평가할 TTL 후보가 없음"
                            + (excludedTtlsSec.isEmpty() ? "" : " (제외: " + seconds(excludedTtlsSec) + ")"));
        }

        List<Candidate> withinStaleness = candidates.stream()
                .filter(c -> maxStalenessSec == null || c.ttlSec() <= maxStalenessSec)
                .toList();
        if (withinStaleness.isEmpty()) {
            return new Recommendation(Verdict.DONT_CACHE, null, null,
                    "허용 staleness " + maxStalenessSec + "초 이하인 TTL 후보가 없음" + excludedNote);
        }
        List<Candidate> eligible = withinStaleness.stream()
                .filter(c -> c.staleRate() <= params.maxStaleRate() + EPSILON)
                .toList();
        if (eligible.isEmpty()) {
            double lowestStale = withinStaleness.stream().mapToDouble(Candidate::staleRate).min().orElseThrow();
            return new Recommendation(Verdict.DONT_CACHE, null, null,
                    "모든 TTL 후보에서 stale 비율이 " + percent(params.maxStaleRate()) + "를 넘음 (가장 낮은 값 "
                            + percent(lowestStale) + ")" + excludedNote);
        }

        double maxHit = eligible.stream().mapToDouble(Candidate::hitRate).max().orElseThrow();
        if (maxHit < params.minHitRate() - EPSILON) {
            return new Recommendation(Verdict.DONT_CACHE, null, maxHit,
                    "최대 히트율 " + percent(maxHit) + "로 기준 " + percent(params.minHitRate()) + " 미만, 쓰기 비율 "
                            + percent(writeRatio) + excludedNote);
        }

        double target = maxHit * params.kneeRatio();
        Candidate pick = eligible.stream()
                .filter(c -> c.hitRate() >= target - EPSILON)
                .findFirst()
                .orElseThrow();
        return new Recommendation(Verdict.CACHE, pick.ttlSec(), pick.hitRate(),
                "TTL " + pick.ttlSec() + "초에서 최대 히트율 " + percent(maxHit) + "의 " + percent(params.kneeRatio())
                        + "에 도달 (예상 히트율 " + percent(pick.hitRate()) + ", stale " + percent(pick.staleRate())
                        + ")" + excludedNote);
    }

    private static void checkAscending(List<Candidate> candidates) {
        for (int i = 1; i < candidates.size(); i++) {
            if (candidates.get(i).ttlSec() <= candidates.get(i - 1).ttlSec()) {
                throw new IllegalArgumentException("후보는 TTL 오름차순이어야 합니다");
            }
        }
    }

    /** 0.004 → "0.4%", 0.93 → "93%", 0.0004 → "0.04%" (유효 숫자를 잃지 않게 소수 둘째 자리까지) */
    static String percent(double ratio) {
        BigDecimal value = BigDecimal.valueOf(ratio * 100).setScale(2, RoundingMode.HALF_UP).stripTrailingZeros();
        return value.toPlainString() + "%";
    }

    private static String seconds(List<Integer> ttlsSec) {
        return ttlsSec.stream().map(ttl -> ttl + "초").collect(Collectors.joining(", "));
    }
}
