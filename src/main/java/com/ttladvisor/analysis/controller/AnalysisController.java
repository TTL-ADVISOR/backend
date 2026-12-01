package com.ttladvisor.analysis.controller;

import com.ttladvisor.analysis.domain.entity.Analysis;
import com.ttladvisor.analysis.dto.request.AnalysisRequest;
import com.ttladvisor.analysis.dto.response.AnalysisAcceptedResponse;
import com.ttladvisor.analysis.dto.response.AnalysisResponse;
import com.ttladvisor.analysis.dto.response.EndpointDetailResponse;
import com.ttladvisor.analysis.service.AnalysisService;
import com.ttladvisor.global.security.AuthUser;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** TTL 분석 (API 4-1~4-4). */
@RestController
public class AnalysisController {

    private final AnalysisService analysisService;

    public AnalysisController(AnalysisService analysisService) {
        this.analysisService = analysisService;
    }

    /** 4-1: 바로 202로 응답한다. 진행 상황은 Location의 결과 API를 폴링한다. */
    @PostMapping("/api/uploads/{uploadId}/analyses")
    public ResponseEntity<AnalysisAcceptedResponse> start(@AuthenticationPrincipal AuthUser user,
                                                          @PathVariable long uploadId,
                                                          @Valid @RequestBody(required = false) AnalysisRequest request) {
        Analysis analysis = analysisService.start(user.id(), uploadId, request);
        return ResponseEntity.accepted()
                .location(URI.create("/api/analyses/" + analysis.getId()))
                .body(AnalysisAcceptedResponse.from(analysis));
    }

    /** 4-2 */
    @GetMapping("/api/uploads/{uploadId}/analyses")
    public List<AnalysisResponse> list(@AuthenticationPrincipal AuthUser user, @PathVariable long uploadId) {
        return analysisService.list(user.id(), uploadId);
    }

    /** 4-3 */
    @GetMapping("/api/analyses/{analysisId}")
    public AnalysisResponse get(@AuthenticationPrincipal AuthUser user, @PathVariable long analysisId) {
        return analysisService.get(user.id(), analysisId);
    }

    /** 4-4 */
    @GetMapping("/api/analyses/{analysisId}/endpoints/{resultId}")
    public EndpointDetailResponse endpoint(@AuthenticationPrincipal AuthUser user, @PathVariable long analysisId,
                                           @PathVariable long resultId) {
        return analysisService.endpoint(user.id(), analysisId, resultId);
    }
}
