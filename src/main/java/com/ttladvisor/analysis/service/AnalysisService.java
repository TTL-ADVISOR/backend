package com.ttladvisor.analysis.service;

import com.ttladvisor.analysis.domain.entity.Analysis;
import com.ttladvisor.analysis.domain.entity.EndpointResult;
import com.ttladvisor.analysis.domain.enums.AnalysisStatus;
import com.ttladvisor.analysis.domain.enums.Verdict;
import com.ttladvisor.analysis.dto.request.AnalysisRequest;
import com.ttladvisor.analysis.dto.response.AnalysisResponse;
import com.ttladvisor.analysis.dto.response.EndpointDetailResponse;
import com.ttladvisor.analysis.repository.AnalysisRepository;
import com.ttladvisor.analysis.repository.EndpointResultRepository;
import com.ttladvisor.analysis.repository.TtlSimPointRepository;
import com.ttladvisor.config.AsyncConfig;
import com.ttladvisor.global.error.ApiException;
import com.ttladvisor.global.error.ErrorCode;
import com.ttladvisor.project.repository.EndpointPolicyRepository;
import com.ttladvisor.upload.domain.entity.LogUpload;
import com.ttladvisor.upload.domain.enums.UploadStatus;
import com.ttladvisor.upload.service.UploadService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

/** 분석 실행·조회·내보내기 (API 4-1~4-5). 계산은 {@link AnalysisJob}이 백그라운드에서 한다. */
@Service
public class AnalysisService {

    private final UploadService uploadService;
    private final EndpointPolicyRepository policies;
    private final AnalysisRepository analyses;
    private final EndpointResultRepository results;
    private final TtlSimPointRepository points;
    private final AnalysisJob job;
    private final ConfigExporter exporter;
    private final TaskExecutor executor;
    private final ObjectMapper objectMapper;
    private final Clock clock;

    public AnalysisService(UploadService uploadService, EndpointPolicyRepository policies,
                           AnalysisRepository analyses, EndpointResultRepository results,
                           TtlSimPointRepository points, AnalysisJob job, ConfigExporter exporter,
                           @Qualifier(AsyncConfig.JOB_EXECUTOR) TaskExecutor executor, ObjectMapper objectMapper,
                           Clock clock) {
        this.uploadService = uploadService;
        this.policies = policies;
        this.analyses = analyses;
        this.results = results;
        this.points = points;
        this.job = job;
        this.exporter = exporter;
        this.executor = executor;
        this.objectMapper = objectMapper;
        this.clock = clock;
    }

    /**
     * 파라미터와 정책을 스냅샷으로 저장하고 분석을 작업 큐에 넣는다.
     * 트랜잭션을 걸지 않는다: 분석 행이 커밋된 뒤에 작업이 시작되어야 작업 스레드가 행을 볼 수 있다.
     */
    public Analysis start(long ownerId, long uploadId, AnalysisRequest request) {
        LogUpload upload = uploadService.get(ownerId, uploadId);
        if (upload.getStatus() != UploadStatus.PARSED) {
            throw new ApiException(ErrorCode.UPLOAD_NOT_PARSED,
                    Map.of("uploadId", uploadId, "status", upload.getStatus()));
        }
        AnalysisParams params = paramsOf(upload, request);
        Instant now = Instant.now(clock).truncatedTo(ChronoUnit.MILLIS);
        Analysis analysis = analyses.save(new Analysis(upload, objectMapper.writeValueAsString(params), now));

        try {
            long analysisId = analysis.getId();
            executor.execute(() -> job.run(analysisId, uploadId));
        } catch (TaskRejectedException e) {
            analyses.deleteById(analysis.getId());
            throw e;
        }
        return analysis;
    }

    @Transactional(readOnly = true)
    public List<AnalysisResponse> list(long ownerId, long uploadId) {
        uploadService.get(ownerId, uploadId);
        return analyses.findByUploadIdOrderByCreatedAtDescIdDesc(uploadId).stream()
                .map(analysis -> response(analysis, false))
                .toList();
    }

    @Transactional(readOnly = true)
    public AnalysisResponse get(long ownerId, long analysisId) {
        return response(owned(ownerId, analysisId), true);
    }

    @Transactional(readOnly = true)
    public EndpointDetailResponse endpoint(long ownerId, long analysisId, long resultId) {
        owned(ownerId, analysisId);
        EndpointResult result = results.findByIdAndAnalysisId(resultId, analysisId)
                .orElseThrow(() -> new ApiException(ErrorCode.ENDPOINT_RESULT_NOT_FOUND,
                        Map.of("analysisId", analysisId, "resultId", resultId)));
        return EndpointDetailResponse.from(result, points.findByEndpointResultIdOrderByTtlSecAsc(resultId));
    }

    /** 4-5: 끝난 분석만 내보낸다. 요청 수가 많은 순 */
    @Transactional(readOnly = true)
    public String export(long ownerId, long analysisId, boolean json, boolean includeAll) {
        Analysis analysis = owned(ownerId, analysisId);
        if (analysis.getStatus() != AnalysisStatus.DONE) {
            throw new ApiException(ErrorCode.ANALYSIS_NOT_DONE,
                    Map.of("analysisId", analysisId, "status", analysis.getStatus()));
        }
        List<EndpointResult> endpoints = results.findByAnalysisIdOrderByRequestCountDescPatternAsc(analysisId);
        return json
                ? exporter.json(endpoints, includeAll)
                : exporter.yaml(analysisId, analysis.getUpload().getId(), endpoints, includeAll);
    }

    private Analysis owned(long ownerId, long analysisId) {
        return analyses.findOwned(analysisId, ownerId)
                .orElseThrow(() -> new ApiException(ErrorCode.ANALYSIS_NOT_FOUND, Map.of("analysisId", analysisId)));
    }

    /** DONE이 아니면 summary와 endpoints는 null이다. 목록(4-2)은 endpoints를 뺀다. */
    private AnalysisResponse response(Analysis analysis, boolean withEndpoints) {
        AnalysisParams params = objectMapper.readValue(analysis.getParams(), AnalysisParams.class);
        if (analysis.getStatus() != AnalysisStatus.DONE) {
            return AnalysisResponse.of(analysis, params, null, withEndpoints ? Optional.empty() : null);
        }
        List<EndpointResult> endpoints =
                results.findByAnalysisIdOrderByRequestCountDescPatternAsc(analysis.getId());
        var summary = new AnalysisResponse.Summary(endpoints.size(), count(endpoints, Verdict.CACHE),
                count(endpoints, Verdict.DONT_CACHE), count(endpoints, Verdict.INSUFFICIENT_DATA),
                endpoints.stream().mapToLong(EndpointResult::getRequestCount).sum(),
                points.sumSavedAtRecommendedTtl(analysis.getId()));
        return AnalysisResponse.of(analysis, params, summary,
                withEndpoints ? Optional.of(endpoints.stream().map(AnalysisResponse.Endpoint::from).toList()) : null);
    }

    private static int count(List<EndpointResult> endpoints, Verdict verdict) {
        return (int) endpoints.stream().filter(e -> e.getVerdict() == verdict).count();
    }

    private AnalysisParams paramsOf(LogUpload upload, AnalysisRequest request) {
        AnalysisRequest r = request == null ? AnalysisRequest.empty() : request;
        List<Integer> requested = r.candidateTtlsSec() == null ? AnalysisParams.DEFAULT_TTLS : r.candidateTtlsSec();
        var split = AnalysisParams.splitByDuration(requested,
                Duration.between(upload.getRangeStart(), upload.getRangeEnd()));
        var snapshot = policies.findByProjectIdOrderByIdAsc(upload.getProject().getId()).stream()
                .map(p -> new AnalysisParams.Policy(p.getMethod(), p.getPattern(), p.getMaxStalenessSec(),
                        p.isCustomPattern()))
                .toList();
        var defaults = TtlRecommender.Params.DEFAULTS;
        return new AnalysisParams(split.included(), split.excluded(), r.defaultMaxStalenessSec(),
                r.maxStaleRate() == null ? defaults.maxStaleRate() : r.maxStaleRate(),
                r.kneeRatio() == null ? defaults.kneeRatio() : r.kneeRatio(),
                r.minRequestCount() == null ? defaults.minRequestCount() : r.minRequestCount(),
                r.minHitRate() == null ? defaults.minHitRate() : r.minHitRate(),
                r.invalidateOnWrite() == null || r.invalidateOnWrite(), snapshot);
    }
}
