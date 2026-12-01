package com.ttladvisor.analysis.repository;

import java.time.Instant;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/** 분석 작업의 상태 전이. 조건부 UPDATE 한 문장이라 두 번 시작되거나 끝난 분석이 되돌아가지 않는다. */
@Repository
public class AnalysisStatusJdbcRepository {

    private final JdbcTemplate jdbc;

    public AnalysisStatusJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** PENDING → RUNNING */
    public boolean start(long analysisId) {
        return jdbc.update("UPDATE analysis SET status = 'RUNNING' WHERE id = ? AND status = 'PENDING'",
                analysisId) == 1;
    }

    /** RUNNING → DONE */
    public boolean complete(long analysisId, Instant finishedAt) {
        return jdbc.update("UPDATE analysis SET status = 'DONE', finished_at = ? WHERE id = ? AND status = 'RUNNING'",
                finishedAt, analysisId) == 1;
    }

    /** PENDING·RUNNING → FAILED */
    public void fail(long analysisId, String reason, Instant finishedAt) {
        jdbc.update("""
                UPDATE analysis SET status = 'FAILED', failure_reason = ?, finished_at = ?
                WHERE id = ? AND status IN ('PENDING', 'RUNNING')
                """, reason, finishedAt, analysisId);
    }
}
