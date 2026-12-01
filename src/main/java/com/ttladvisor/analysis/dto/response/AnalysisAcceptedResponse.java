package com.ttladvisor.analysis.dto.response;

import com.ttladvisor.analysis.domain.entity.Analysis;
import com.ttladvisor.analysis.domain.enums.AnalysisStatus;

/** 4-1의 202 응답 */
public record AnalysisAcceptedResponse(Long id, AnalysisStatus status) {

    public static AnalysisAcceptedResponse from(Analysis analysis) {
        return new AnalysisAcceptedResponse(analysis.getId(), analysis.getStatus());
    }
}
