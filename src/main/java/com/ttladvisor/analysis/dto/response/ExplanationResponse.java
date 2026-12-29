package com.ttladvisor.analysis.dto.response;

import com.ttladvisor.analysis.domain.entity.EndpointExplanation;
import java.time.Instant;

/**
 * 4-6 AI 설명.
 *
 * @param enabled     서버에 AI 키가 있어 새 설명을 만들 수 있는지
 * @param explanation 만들어 둔 설명. 아직 없으면 null
 */
public record ExplanationResponse(boolean enabled, Explanation explanation) {

    public record Explanation(String summary, String reasoning, String caution, String model, Instant createdAt) {
    }

    public static ExplanationResponse of(boolean enabled, EndpointExplanation e) {
        return new ExplanationResponse(enabled, e == null ? null
                : new Explanation(e.getSummary(), e.getReasoning(), e.getCaution(), e.getModel(), e.getCreatedAt()));
    }
}
