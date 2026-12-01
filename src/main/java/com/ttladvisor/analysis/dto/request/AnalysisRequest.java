package com.ttladvisor.analysis.dto.request;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import java.util.List;

/** 4-1 분석 실행. 본문과 각 필드는 생략할 수 있고, 생략하면 기본값을 쓴다. */
public record AnalysisRequest(
        @Size(min = 1, max = 30, message = "TTL 후보는 1~30개여야 합니다.")
        List<@NotNull(message = "TTL 후보에 빈 값이 있습니다.")
             @Min(value = 1, message = "TTL은 1초 이상이어야 합니다.")
             @Max(value = 604800, message = "TTL은 604800초 이하여야 합니다.") Integer> candidateTtlsSec,
        @Min(value = 1, message = "허용 staleness는 1초 이상이어야 합니다.") Integer defaultMaxStalenessSec,
        @DecimalMin(value = "0", message = "0 이상이어야 합니다.")
        @DecimalMax(value = "1", message = "1 이하여야 합니다.") Double maxStaleRate,
        @DecimalMin(value = "0", inclusive = false, message = "0보다 커야 합니다.")
        @DecimalMax(value = "1", message = "1 이하여야 합니다.") Double kneeRatio,
        @PositiveOrZero(message = "0 이상이어야 합니다.") Long minRequestCount,
        @DecimalMin(value = "0", message = "0 이상이어야 합니다.")
        @DecimalMax(value = "1", message = "1 이하여야 합니다.") Double minHitRate,
        Boolean invalidateOnWrite) {

    public static AnalysisRequest empty() {
        return new AnalysisRequest(null, null, null, null, null, null, null);
    }

    @AssertTrue(message = "TTL 후보는 중복 없이 오름차순이어야 합니다.")
    public boolean isCandidateTtlsAscending() {
        if (candidateTtlsSec == null) {
            return true;
        }
        for (int i = 1; i < candidateTtlsSec.size(); i++) {
            Integer previous = candidateTtlsSec.get(i - 1);
            Integer current = candidateTtlsSec.get(i);
            if (previous != null && current != null && current <= previous) {
                return false;
            }
        }
        return true;
    }
}
