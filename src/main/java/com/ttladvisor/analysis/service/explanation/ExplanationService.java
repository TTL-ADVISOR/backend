package com.ttladvisor.analysis.service.explanation;

import com.ttladvisor.analysis.domain.entity.Analysis;
import com.ttladvisor.analysis.domain.entity.EndpointExplanation;
import com.ttladvisor.analysis.domain.entity.EndpointResult;
import com.ttladvisor.analysis.dto.response.ExplanationResponse;
import com.ttladvisor.analysis.repository.AnalysisRepository;
import com.ttladvisor.analysis.repository.EndpointExplanationRepository;
import com.ttladvisor.analysis.repository.EndpointResultRepository;
import com.ttladvisor.analysis.repository.TtlSimPointRepository;
import com.ttladvisor.analysis.service.AnalysisParams;
import com.ttladvisor.config.AppProperties;
import com.ttladvisor.global.error.ApiException;
import com.ttladvisor.global.error.ErrorCode;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

/**
 * 엔드포인트 결과의 AI 설명 (API 4-6, 4-7). 판정과 TTL은 추천기가 정하고 AI는 글만 쓴다.
 * AI 응답을 기다리는 동안 DB 커넥션을 잡지 않도록 트랜잭션을 걸지 않는다.
 */
@Service
public class ExplanationService {

    private static final Logger log = LoggerFactory.getLogger(ExplanationService.class);
    private static final int MAX_ATTEMPTS = 2;

    private final AnalysisRepository analyses;
    private final EndpointResultRepository results;
    private final TtlSimPointRepository points;
    private final EndpointExplanationRepository explanations;
    private final ExplanationClient client;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final int dailyLimit;
    /** 지금 설명을 만들고 있는 사용자. 연속 클릭으로 두 번 호출하는 것을 막는다 (서버 한 대 가정) */
    private final Set<Long> generating = ConcurrentHashMap.newKeySet();

    public ExplanationService(AnalysisRepository analyses, EndpointResultRepository results,
                              TtlSimPointRepository points, EndpointExplanationRepository explanations,
                              ExplanationClient client, ObjectMapper objectMapper, Clock clock,
                              AppProperties properties) {
        this.analyses = analyses;
        this.results = results;
        this.points = points;
        this.explanations = explanations;
        this.client = client;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.dailyLimit = properties.ai().dailyLimitPerUser();
    }

    /** 4-6: AI를 부르지 않고 만들어 둔 설명만 본다 */
    public ExplanationResponse get(long ownerId, long analysisId, long resultId) {
        result(owned(ownerId, analysisId), resultId);
        return ExplanationResponse.of(client.enabled(), explanations.findByEndpointResultId(resultId).orElse(null));
    }

    /** 4-7: 만들어 둔 설명이 있으면 그대로 주고, 없으면 만들어 저장한다 */
    public ExplanationResponse create(long ownerId, long analysisId, long resultId) {
        Analysis analysis = owned(ownerId, analysisId);
        EndpointResult result = result(analysis, resultId);
        if (!generating.add(ownerId)) {
            throw new ApiException(ErrorCode.RESOURCE_BUSY, "AI 설명을 만들고 있습니다.", Map.of("resultId", resultId));
        }
        try {
            EndpointExplanation saved = explanations.findByEndpointResultId(resultId).orElse(null);
            if (saved == null) {
                saved = generate(ownerId, analysis, result);
            }
            return ExplanationResponse.of(client.enabled(), saved);
        } finally {
            generating.remove(ownerId);
        }
    }

    private EndpointExplanation generate(long ownerId, Analysis analysis, EndpointResult result) {
        if (!client.enabled()) {
            throw new ApiException(ErrorCode.AI_DISABLED);
        }
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MILLIS);
        if (explanations.countByOwnerSince(ownerId, now.minus(Duration.ofDays(1))) >= dailyLimit) {
            throw new ApiException(ErrorCode.AI_DAILY_LIMIT_EXCEEDED, Map.of("limit", dailyLimit));
        }
        ExplanationFacts facts = ExplanationFacts.of(result,
                points.findByEndpointResultIdOrderByTtlSecAsc(result.getId()),
                objectMapper.readValue(analysis.getParams(), AnalysisParams.class));
        for (int attempt = 1; attempt <= MAX_ATTEMPTS; attempt++) {
            ExplanationClient.Draft draft = client.explain(facts.text());
            if (facts.supports(draft.text())) {
                return explanations.save(new EndpointExplanation(result, draft.summary(), draft.reasoning(),
                        draft.caution(), client.model(), now));
            }
            log.warn("AI 설명에 분석 결과와 다른 숫자가 있어 버림: resultId={}, 시도={}", result.getId(), attempt);
        }
        throw new ApiException(ErrorCode.AI_UNAVAILABLE);
    }

    private Analysis owned(long ownerId, long analysisId) {
        return analyses.findOwned(analysisId, ownerId)
                .orElseThrow(() -> new ApiException(ErrorCode.ANALYSIS_NOT_FOUND, Map.of("analysisId", analysisId)));
    }

    private EndpointResult result(Analysis analysis, long resultId) {
        return results.findByIdAndAnalysisId(resultId, analysis.getId())
                .orElseThrow(() -> new ApiException(ErrorCode.ENDPOINT_RESULT_NOT_FOUND,
                        Map.of("analysisId", analysis.getId(), "resultId", resultId)));
    }
}
