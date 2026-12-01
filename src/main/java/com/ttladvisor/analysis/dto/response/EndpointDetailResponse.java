package com.ttladvisor.analysis.dto.response;

import com.ttladvisor.analysis.domain.entity.EndpointResult;
import com.ttladvisor.analysis.domain.entity.TtlSimPoint;
import com.ttladvisor.analysis.domain.enums.Verdict;
import java.util.List;

/** 4-4 엔드포인트 상세 */
public record EndpointDetailResponse(Long id, String method, String pattern, int requestCount, int uniqueKeys,
                                     double writeRatio, Double avgLatencyMs, Integer medianChangeIntervalSec,
                                     Integer maxStalenessSec, Integer recommendedTtlSec, Double expectedHitRate,
                                     Verdict verdict, String reason, List<Point> points) {

    public record Point(int ttlSec, double hitRate, double staleRate, long savedBackendMs, long peakMemoryBytes) {
    }

    public static EndpointDetailResponse from(EndpointResult r, List<TtlSimPoint> points) {
        return new EndpointDetailResponse(r.getId(), r.getMethod(), r.getPattern(), r.getRequestCount(),
                r.getUniqueKeys(), r.getWriteRatio(), r.getAvgLatencyMs(), r.getMedianChangeIntervalSec(),
                r.getMaxStalenessSec(), r.getRecommendedTtlSec(), r.getExpectedHitRate(), r.getVerdict(),
                r.getReason(), points.stream()
                        .map(p -> new Point(p.getTtlSec(), p.getHitRate(), p.getStaleRate(), p.getSavedBackendMs(),
                                p.getPeakMemoryBytes()))
                        .toList());
    }
}
