package com.ttladvisor.analysis.service;

import com.ttladvisor.analysis.domain.enums.AnalysisStatus;
import com.ttladvisor.analysis.repository.AnalysisRepository;
import java.util.EnumSet;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 서버가 분석 도중 꺼지면 PENDING·RUNNING에 영원히 남아 프로젝트도 삭제할 수 없다.
 * 시작할 때 이런 분석을 FAILED로 바꾼다 (v1은 서버 한 대를 가정, {@code UploadRecovery} 참고).
 */
@Component
public class AnalysisRecovery {

    static final String REASON_INTERRUPTED = "서버가 다시 시작되어 분석이 중단되었습니다. 다시 실행해 주세요";
    private static final Logger log = LoggerFactory.getLogger(AnalysisRecovery.class);

    private final AnalysisRepository analyses;
    private final AnalysisJob job;

    public AnalysisRecovery(AnalysisRepository analyses, AnalysisJob job) {
        this.analyses = analyses;
        this.job = job;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void failInterruptedAnalyses() {
        List<Long> interrupted =
                analyses.findIdsByStatusIn(EnumSet.of(AnalysisStatus.PENDING, AnalysisStatus.RUNNING));
        interrupted.forEach(id -> job.fail(id, REASON_INTERRUPTED));
        if (!interrupted.isEmpty()) {
            log.warn("중단된 분석 {}건을 실패로 처리: {}", interrupted.size(), interrupted);
        }
    }
}
