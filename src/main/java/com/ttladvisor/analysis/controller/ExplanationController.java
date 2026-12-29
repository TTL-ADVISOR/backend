package com.ttladvisor.analysis.controller;

import com.ttladvisor.analysis.dto.response.ExplanationResponse;
import com.ttladvisor.analysis.service.explanation.ExplanationService;
import com.ttladvisor.global.security.AuthUser;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** 엔드포인트 결과의 AI 설명 (API 4-6, 4-7). */
@RestController
@RequestMapping("/api/analyses/{analysisId}/endpoints/{resultId}/explanation")
public class ExplanationController {

    private final ExplanationService explanationService;

    public ExplanationController(ExplanationService explanationService) {
        this.explanationService = explanationService;
    }

    /** 4-6 */
    @GetMapping
    public ExplanationResponse get(@AuthenticationPrincipal AuthUser user, @PathVariable long analysisId,
                                   @PathVariable long resultId) {
        return explanationService.get(user.id(), analysisId, resultId);
    }

    /** 4-7: AI 응답을 기다렸다가 돌려준다 */
    @PostMapping
    public ExplanationResponse create(@AuthenticationPrincipal AuthUser user, @PathVariable long analysisId,
                                      @PathVariable long resultId) {
        return explanationService.create(user.id(), analysisId, resultId);
    }
}
