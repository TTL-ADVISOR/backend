package com.ttladvisor.upload.repository;

import com.ttladvisor.analysis.service.LogAnalyzer;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * request_log는 대량 테이블이라 JPA 대신 JdbcTemplate으로 다룬다.
 */
@Repository
public class RequestLogJdbcRepository {

    private final JdbcTemplate jdbc;

    public RequestLogJdbcRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 저장할 요청 로그 한 줄. 키는 {@code RequestKeys}로 만든다. */
    public record Row(Instant ts, String method, String resourceKey, String cacheKey, int statusCode,
                      Integer latencyMs, Integer respSize, String respHash) {
    }

    /** 한 번의 배치 insert로 저장한다 (rewriteBatchedStatements로 다중 VALUES 한 문장이 된다). */
    public void insertBatch(long uploadId, List<Row> rows) {
        jdbc.batchUpdate("""
                INSERT INTO request_log
                    (upload_id, ts, method, resource_key, cache_key, status_code, latency_ms, resp_size, resp_hash)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """, rows, rows.size(), (ps, row) -> {
            ps.setLong(1, uploadId);
            ps.setObject(2, row.ts());
            ps.setString(3, row.method());
            ps.setString(4, row.resourceKey());
            ps.setString(5, row.cacheKey());
            ps.setInt(6, row.statusCode());
            ps.setObject(7, row.latencyMs());
            ps.setObject(8, row.respSize());
            ps.setString(9, row.respHash());
        });
    }

    /**
     * 업로드의 요청 로그를 시간순(같은 시각은 저장한 순서)으로 모두 넘긴다.
     * 한 번에 다 읽지 않고 (ts, id) 다음부터 pageSize행씩 읽는다. 인덱스 (upload_id, ts)를 그대로 쓴다.
     */
    public void forEachInTimeOrder(long uploadId, int pageSize, Consumer<LogAnalyzer.Entry> consumer) {
        Cursor cursor = new Cursor();
        int read;
        do {
            String after = cursor.ts == null ? "" : " AND (ts > ? OR (ts = ? AND id > ?))";
            Object[] args = cursor.ts == null
                    ? new Object[] {uploadId, pageSize}
                    : new Object[] {uploadId, cursor.ts, cursor.ts, cursor.id, pageSize};
            String sql = "SELECT id, ts, method, resource_key, cache_key, status_code, latency_ms, resp_size, resp_hash"
                    + " FROM request_log WHERE upload_id = ?" + after + " ORDER BY ts, id LIMIT ?";
            List<LogAnalyzer.Entry> page = jdbc.query(sql, (rs, n) -> {
                cursor.id = rs.getLong("id");
                cursor.ts = rs.getTimestamp("ts");
                return new LogAnalyzer.Entry(cursor.ts.getTime(), rs.getString("method"),
                        rs.getString("resource_key"), rs.getString("cache_key"), rs.getInt("status_code"),
                        rs.getObject("latency_ms", Integer.class), rs.getObject("resp_size", Integer.class),
                        rs.getString("resp_hash"));
            }, args);
            page.forEach(consumer);
            read = page.size();
        } while (read == pageSize);
    }

    /** 다음 페이지의 시작점 */
    private static final class Cursor {
        private Timestamp ts;
        private long id;
    }

    public long countByUploadId(long uploadId) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM request_log WHERE upload_id = ?", Long.class, uploadId);
        return count == null ? 0 : count;
    }

    /**
     * 업로드의 요청 로그를 batchSize 단위로 나눠 지운다.
     * 트랜잭션 밖에서 호출하면 배치마다 커밋되어, 수백만 행을 한 트랜잭션에서 지울 때의
     * 긴 락과 거대한 undo 로그를 피한다.
     *
     * @return 삭제한 전체 행 수
     */
    public long deleteByUploadId(long uploadId, int batchSize) {
        long total = 0;
        int deleted;
        do {
            deleted = jdbc.update("DELETE FROM request_log WHERE upload_id = ? LIMIT ?", uploadId, batchSize);
            total += deleted;
        } while (deleted == batchSize);
        return total;
    }
}
