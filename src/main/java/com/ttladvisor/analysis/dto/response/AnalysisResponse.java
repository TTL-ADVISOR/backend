package com.ttladvisor.analysis.dto.response;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.ttladvisor.analysis.domain.entity.Analysis;
import com.ttladvisor.analysis.domain.entity.EndpointResult;
import com.ttladvisor.analysis.domain.enums.AnalysisStatus;
import com.ttladvisor.analysis.domain.enums.Verdict;
import com.ttladvisor.analysis.service.AnalysisParams;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * 4-3 분석 결과. 목록(4-2)은 {@code endpoints}를 뺀 같은 형식이다.
 * DONE이 아니면 summary와 endpoints는 null이다. {@code endpoints}가 {@code Optional}인 것은
 * "목록이라 필드 자체를 생략"(null)과 "DONE이 아니라 null"(빈 Optional)을 구분하려는 것이다.
 */
public record AnalysisResponse(Long id, Long uploadId, AnalysisStatus status, AnalysisParams params, Instant createdAt,
                               Instant finishedAt, String failureReason, Summary summary,
                               @JsonInclude(JsonInclude.Include.NON_NULL) Optional<List<Endpoint>> endpoints) {

    public record Summary(int endpointCount, int cacheCount, int dontCacheCount, int insufficientDataCount,
                          long totalRequests, long expectedSavedBackendMs) {
    }

    public record Endpoint(Long id, String method, String pattern, int requestCount, int uniqueKeys,
                           double writeRatio, Double avgLatencyMs, Integer recommendedTtlSec, Double expectedHitRate,
                           Verdict verdict) {

        public static Endpoint from(EndpointResult r) {
            return new Endpoint(r.getId(), r.getMethod(), r.getPattern(), r.getRequestCount(), r.getUniqueKeys(),
                    r.getWriteRatio(), r.getAvgLatencyMs(), r.getRecommendedTtlSec(), r.getExpectedHitRate(),
                    r.getVerdict());
        }
    }

    public static AnalysisResponse of(Analysis a, AnalysisParams params, Summary summary, Optional<List<Endpoint>> e) {
        return new AnalysisResponse(a.getId(), a.getUpload().getId(), a.getStatus(), params, a.getCreatedAt(),
                a.getFinishedAt(), a.getFailureReason(), summary, e);
    }
}
