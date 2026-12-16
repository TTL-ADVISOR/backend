package com.ttladvisor.analysis.service;

import com.ttladvisor.analysis.domain.entity.Analysis;
import com.ttladvisor.analysis.domain.entity.EndpointResult;
import com.ttladvisor.analysis.domain.entity.TtlSimPoint;
import com.ttladvisor.analysis.repository.AnalysisRepository;
import com.ttladvisor.analysis.repository.AnalysisStatusJdbcRepository;
import com.ttladvisor.analysis.repository.EndpointResultRepository;
import com.ttladvisor.analysis.repository.TtlSimPointRepository;
import com.ttladvisor.config.AppProperties;
import com.ttladvisor.upload.repository.RequestLogJdbcRepository;
import com.ttladvisor.upload.service.PathNormalizer;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;

/**
 * 분석 하나를 실행하는 백그라운드 작업 (PENDING → RUNNING → DONE | FAILED).
 * 로그는 트랜잭션 없이 페이지 단위로 읽고, 결과 저장과 DONE 전환만 한 트랜잭션으로 묶어
 * 일부만 저장된 결과가 보이지 않게 한다.
 */
@Component
public class AnalysisJob {

    static final String REASON_TOO_MANY_PATTERNS =
            "경로 패턴이 너무 많습니다. 정책에 커스텀 패턴을 등록한 뒤 다시 분석해 주세요";
    static final String REASON_TOO_LARGE = "로그가 너무 커서 분석하지 못했습니다. TTL 후보를 줄여 다시 시도해 주세요";
    static final String REASON_UNEXPECTED = "분석하지 못했습니다. 다시 시도해 주세요";
    private static final Logger log = LoggerFactory.getLogger(AnalysisJob.class);

    private final AnalysisRepository analyses;
    private final AnalysisStatusJdbcRepository status;
    private final EndpointResultRepository results;
    private final TtlSimPointRepository points;
    private final RequestLogJdbcRepository requestLogs;
    private final TransactionTemplate transaction;
    private final ObjectMapper objectMapper;
    private final Clock clock;
    private final AppProperties.Analysis settings;

    public AnalysisJob(AnalysisRepository analyses, AnalysisStatusJdbcRepository status,
                       EndpointResultRepository results, TtlSimPointRepository points,
                       RequestLogJdbcRepository requestLogs, TransactionTemplate transaction,
                       ObjectMapper objectMapper, Clock clock, AppProperties properties) {
        this.analyses = analyses;
        this.status = status;
        this.results = results;
        this.points = points;
        this.requestLogs = requestLogs;
        this.transaction = transaction;
        this.objectMapper = objectMapper;
        this.clock = clock;
        this.settings = properties.analysis();
    }

    public void run(long analysisId, long uploadId) {
        try {
            if (!status.start(analysisId)) {
                log.info("분석 {}는 이미 처리 중이거나 삭제되어 건너뜀", analysisId);
                return;
            }
            AnalysisParams params = objectMapper.readValue(
                    analyses.findById(analysisId).orElseThrow().getParams(), AnalysisParams.class);
            save(analysisId, analyze(uploadId, params));
        } catch (LogAnalyzer.TooManyPatternsException e) {
            fail(analysisId, REASON_TOO_MANY_PATTERNS);
        } catch (OutOfMemoryError e) {
            log.error("분석 {} 메모리 부족", analysisId, e);
            fail(analysisId, REASON_TOO_LARGE);
        } catch (RuntimeException e) {
            log.error("분석 {} 실패", analysisId, e);
            fail(analysisId, REASON_UNEXPECTED);
        }
    }

    void fail(long analysisId, String reason) {
        status.fail(analysisId, reason, now());
    }

    private List<LogAnalyzer.EndpointAnalysis> analyze(long uploadId, AnalysisParams params) {
        PathNormalizer normalizer = new PathNormalizer(params.policies().stream()
                .filter(AnalysisParams.Policy::isCustomPattern)
                .map(p -> new PathNormalizer.CustomPattern(p.method(), p.pattern()))
                .toList());
        LogAnalyzer analyzer = new LogAnalyzer(params, normalizer, settings.maxPatterns());
        requestLogs.forEachInTimeOrder(uploadId, settings.pageSize(), analyzer::accept);
        return analyzer.finish();
    }

    private void save(long analysisId, List<LogAnalyzer.EndpointAnalysis> endpoints) {
        transaction.executeWithoutResult(tx -> {
            Analysis analysis = analyses.getReferenceById(analysisId);
            for (var e : endpoints) {
                var r = e.recommendation();
                EndpointResult result = results.save(new EndpointResult(analysis, e.method(), e.pattern(),
                        e.requestCount(), e.uniqueKeys(), e.writeRatio(), e.avgLatencyMs(),
                        e.medianChangeIntervalSec(), e.maxStalenessSec(), r.ttlSec(), r.expectedHitRate(),
                        r.verdict(), truncate(r.reason())));
                points.saveAll(e.points().stream()
                        .map(p -> new TtlSimPoint(result, p.ttlSec(), p.hitRate(), p.staleRate(),
                                p.savedBackendMs(), p.peakMemoryBytes()))
                        .toList());
            }
            if (!status.complete(analysisId, now())) {
                tx.setRollbackOnly();
            }
        });
        log.info("분석 {} 완료: 패턴 {}개", analysisId, endpoints.size());
    }

    private static String truncate(String reason) {
        return reason.length() <= 500 ? reason : reason.substring(0, 500);
    }

    private Instant now() {
        return Instant.now(clock).truncatedTo(ChronoUnit.MILLIS);
    }
}
