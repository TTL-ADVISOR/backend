package com.ttladvisor.analysis.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.ttladvisor.TestData;
import com.ttladvisor.TestcontainersConfiguration;
import com.ttladvisor.analysis.service.AnalysisRecovery;
import com.ttladvisor.global.security.AuthUser;
import com.ttladvisor.upload.repository.RequestLogJdbcRepository;
import jakarta.servlet.http.Cookie;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** 페이지를 7행으로 줄여, 같은 시각의 행이 페이지 경계에 걸려도 빠지거나 겹치지 않는지 함께 본다. */
@SpringBootTest(properties = {"app.analysis.page-size=7", "app.ai.gemini.api-key="})
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AnalysisApiTest {

    private static final String CSRF = "test-csrf-token";
    private static final Instant START = Instant.parse("2026-11-22T00:00:00Z");

    @Autowired
    WebApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RequestLogJdbcRepository requestLogs;

    @Autowired
    AnalysisRecovery recovery;

    MockMvc mvc;
    MockMvc otherMvc;
    long projectId;
    long uploadId;

    @BeforeEach
    void setUp() {
        TestData.deleteAll(jdbc);
        mvc = mvcAs(TestData.insertUser(jdbc, "owner@example.com"));
        otherMvc = mvcAs(TestData.insertUser(jdbc, "other@example.com"));
        jdbc.update("INSERT INTO project (owner_id, name, created_at) SELECT id, '쇼핑몰', NOW(3) FROM users"
                + " WHERE email = 'owner@example.com'");
        projectId = jdbc.queryForObject("SELECT id FROM project", Long.class);
        uploadId = insertUpload("PARSED");

        // 상품 상세: 10초 간격 120번(약 20분), 중간에 같은 시각 요청. 장바구니: 매번 다른 사용자
        List<RequestLogJdbcRepository.Row> rows = new ArrayList<>();
        for (int i = 0; i < 120; i++) {
            Instant at = START.plusSeconds(i * 10L);
            rows.add(row(at, "GET", "/products/1", 40));
            rows.add(row(at, "GET", "/products/1", 40));
            rows.add(row(at, "GET", "/users/" + i + "/cart", 5));
        }
        requestLogs.insertBatch(uploadId, rows);
    }

    @Test
    void 분석하면_202로_응답하고_끝나면_요약과_엔드포인트를_보여_준다() throws Exception {
        var accepted = start(mvc, uploadId, null)
                .andExpect(status().isAccepted())
                .andExpect(header().exists("Location"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andReturn().getResponse();
        long analysisId = ((Number) JsonPath.read(accepted.getContentAsString(), "$.id")).longValue();
        assertThat(accepted.getHeader("Location")).isEqualTo("/api/analyses/" + analysisId);

        String body = awaitFinished(analysisId);

        assertThat((String) JsonPath.read(body, "$.status")).isEqualTo("DONE");
        // 로그 기간 1190초의 절반 595초: 600초부터 제외
        assertThat((List<Integer>) JsonPath.read(body, "$.params.candidateTtlsSec"))
                .containsExactly(1, 5, 10, 30, 60, 120, 300);
        assertThat((List<Integer>) JsonPath.read(body, "$.params.excludedTtlsSec"))
                .containsExactly(600, 1800, 3600, 21600, 86400);
        assertThat((Integer) JsonPath.read(body, "$.summary.endpointCount")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(body, "$.summary.cacheCount")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(body, "$.summary.dontCacheCount")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(body, "$.summary.totalRequests")).isEqualTo(360);
        assertThat((String) JsonPath.read(body, "$.endpoints[0].pattern")).isEqualTo("/products/:id");
        assertThat((Integer) JsonPath.read(body, "$.endpoints[0].requestCount")).isEqualTo(240);
        assertThat((String) JsonPath.read(body, "$.endpoints[0].verdict")).isEqualTo("CACHE");
        assertThat((String) JsonPath.read(body, "$.endpoints[1].pattern")).isEqualTo("/users/:id/cart");
        assertThat((Object) JsonPath.read(body, "$.endpoints[1].recommendedTtlSec")).isNull();

        int ttl = JsonPath.read(body, "$.endpoints[0].recommendedTtlSec");
        long resultId = ((Number) JsonPath.read(body, "$.endpoints[0].id")).longValue();
        String detail = mvc.perform(get("/api/analyses/{a}/endpoints/{r}", analysisId, resultId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points.length()").value(7))
                .andExpect(jsonPath("$.points[0].ttlSec").value(1))
                // 같은 시각의 두 번째 요청은 1초 TTL에서도 hit (페이지를 넘겨도 120개 모두)
                .andExpect(jsonPath("$.points[0].hitRate").value(0.5))
                .andReturn().getResponse().getContentAsString();
        // 요약의 절감 시간 = 추천 TTL 지점의 절감 시간
        List<Number> saved = JsonPath.read(detail, "$.points[?(@.ttlSec == " + ttl + ")].savedBackendMs");
        assertThat(((Number) JsonPath.read(body, "$.summary.expectedSavedBackendMs")).longValue())
                .isEqualTo(saved.getFirst().longValue());

        mvc.perform(get("/api/uploads/{id}/analyses", uploadId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(analysisId))
                .andExpect(jsonPath("$[0].summary.endpointCount").value(2))
                .andExpect(jsonPath("$[0].endpoints").doesNotExist());
    }

    @Test
    void 정책과_본문_파라미터를_스냅샷으로_저장해_쓴다() throws Exception {
        jdbc.update("INSERT INTO endpoint_policy (project_id, method, pattern, max_staleness_sec, is_custom_pattern)"
                + " VALUES (?, 'GET', '/products/:id', 5, FALSE)", projectId);

        long analysisId = idOf(start(mvc, uploadId, "{\"candidateTtlsSec\":[1,5,60],\"minRequestCount\":1000}"));
        jdbc.update("DELETE FROM endpoint_policy"); // 스냅샷이라 영향이 없다
        String body = awaitFinished(analysisId);

        assertThat((Integer) JsonPath.read(body, "$.params.policies[0].maxStalenessSec")).isEqualTo(5);
        assertThat((Boolean) JsonPath.read(body, "$.params.policies[0].isCustomPattern")).isFalse();
        assertThat((Integer) JsonPath.read(body, "$.summary.insufficientDataCount")).isEqualTo(2);
        long resultId = ((Number) JsonPath.read(body, "$.endpoints[0].id")).longValue();
        mvc.perform(get("/api/analyses/{a}/endpoints/{r}", analysisId, resultId))
                .andExpect(jsonPath("$.maxStalenessSec").value(5));
    }

    @Test
    void 커스텀_패턴으로_묶는다() throws Exception {
        jdbc.update("INSERT INTO endpoint_policy (project_id, method, pattern, max_staleness_sec, is_custom_pattern)"
                + " VALUES (?, 'GET', '/users/:name/cart', NULL, TRUE)", projectId);

        String body = awaitFinished(idOf(start(mvc, uploadId, "{}")));

        assertThat((String) JsonPath.read(body, "$.endpoints[1].pattern")).isEqualTo("/users/:name/cart");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"candidateTtlsSec\":[]}",
        "{\"candidateTtlsSec\":[5,1]}",
        "{\"candidateTtlsSec\":[0]}",
        "{\"candidateTtlsSec\":[1,null]}",
        "{\"candidateTtlsSec\":[604801]}",
        "{\"defaultMaxStalenessSec\":0}",
        "{\"maxStaleRate\":1.5}",
        "{\"kneeRatio\":0}",
        "{\"minRequestCount\":-1}",
        "{\"minHitRate\":-0.1}"
    })
    void 잘못된_파라미터는_400이고_분석을_만들지_않는다(String json) throws Exception {
        start(mvc, uploadId, json)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM analysis", Integer.class)).isZero();
    }

    @Test
    void 파싱이_끝나지_않은_업로드는_409다() throws Exception {
        start(mvc, insertUpload("PARSING"), null)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("UPLOAD_NOT_PARSED"));
    }

    @Test
    void 남의_업로드와_분석은_404다() throws Exception {
        long analysisId = idOf(start(mvc, uploadId, null));
        String body = awaitFinished(analysisId);
        long resultId = ((Number) JsonPath.read(body, "$.endpoints[0].id")).longValue();

        start(otherMvc, uploadId, null).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("UPLOAD_NOT_FOUND"));
        otherMvc.perform(get("/api/uploads/{id}/analyses", uploadId)).andExpect(status().isNotFound());
        otherMvc.perform(get("/api/analyses/{id}", analysisId)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ANALYSIS_NOT_FOUND"));
        otherMvc.perform(get("/api/analyses/{a}/endpoints/{r}", analysisId, resultId))
                .andExpect(status().isNotFound());
        // 다른 분석의 결과 ID
        long second = idOf(start(mvc, uploadId, null));
        awaitFinished(second);
        mvc.perform(get("/api/analyses/{a}/endpoints/{r}", second, resultId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ENDPOINT_RESULT_NOT_FOUND"));
    }

    @Test
    void 서버_재시작으로_멈춘_분석은_FAILED가_되고_summary와_endpoints는_null이다() throws Exception {
        jdbc.update("INSERT INTO analysis (upload_id, status, params, created_at) VALUES (?, 'RUNNING', ?, NOW(3))",
                uploadId, "{\"candidateTtlsSec\":[1],\"excludedTtlsSec\":[],\"maxStaleRate\":0.01,\"kneeRatio\":0.9,"
                        + "\"minRequestCount\":100,\"minHitRate\":0.1,\"invalidateOnWrite\":true,\"policies\":[]}");
        long analysisId = jdbc.queryForObject("SELECT id FROM analysis", Long.class);

        recovery.failInterruptedAnalyses();

        String body = mvc.perform(get("/api/analyses/{id}", analysisId)).andReturn().getResponse().getContentAsString();
        assertThat((String) JsonPath.read(body, "$.status")).isEqualTo("FAILED");
        assertThat((String) JsonPath.read(body, "$.failureReason")).contains("다시 시작");
        assertThat(body).contains("\"summary\":null", "\"endpoints\":null");
    }

    @Test
    void 추천_설정을_YAML과_JSON으로_내보낸다() throws Exception {
        long analysisId = idOf(start(mvc, uploadId, null));
        String body = awaitFinished(analysisId);
        int ttl = JsonPath.read(body, "$.endpoints[0].recommendedTtlSec");

        var yaml = mvc.perform(get("/api/analyses/{id}/export", analysisId).accept(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/x-yaml;charset=UTF-8"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(yaml).isEqualTo("# TTL Advisor analysis #" + analysisId + " (upload #" + uploadId + ")\n"
                + "cache:\n  ttl:\n    \"GET /products/:id\": " + ttl + "\n");

        String all = mvc.perform(get("/api/analyses/{id}/export?verdict=ALL", analysisId))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat(all).contains("    # \"GET /users/:id/cart\": DONT_CACHE (최대 히트율 0%, 쓰기 비율 0%)\n");

        String json = mvc.perform(get("/api/analyses/{id}/export?format=json&verdict=ALL", analysisId))
                .andExpect(header().string("Content-Type", "application/json;charset=UTF-8"))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        assertThat((Integer) JsonPath.read(json, "$.cache.ttl['GET /products/:id']")).isEqualTo(ttl);
        assertThat((Object) JsonPath.read(json, "$.cache.ttl['GET /users/:id/cart']")).isNull();
        assertThat((String) JsonPath.read(json, "$._reasons['GET /users/:id/cart']")).startsWith("DONT_CACHE (");

        mvc.perform(get("/api/analyses/{id}/export?format=json", analysisId))
                .andExpect(jsonPath("$._reasons").doesNotExist())
                .andExpect(jsonPath("$.cache.ttl.length()").value(1));
    }

    @Test
    void 캐시_추천이_없으면_빈_목록이고_데이터_부족은_요청_수를_남긴다() throws Exception {
        long analysisId = idOf(start(mvc, uploadId, "{\"minRequestCount\":1000}"));
        awaitFinished(analysisId);

        String yaml = mvc.perform(get("/api/analyses/{id}/export?verdict=ALL", analysisId))
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        assertThat(yaml).contains("  ttl: {}\n", "INSUFFICIENT_DATA (요청 240건)");
    }

    @Test
    void 내보내기는_끝난_내_분석만_되고_잘못된_값은_400이다() throws Exception {
        jdbc.update("INSERT INTO analysis (upload_id, status, params, created_at) VALUES (?, 'RUNNING', '{}', NOW(3))",
                uploadId);
        long running = jdbc.queryForObject("SELECT id FROM analysis", Long.class);

        mvc.perform(get("/api/analyses/{id}/export", running))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ANALYSIS_NOT_DONE"));
        otherMvc.perform(get("/api/analyses/{id}/export", running)).andExpect(status().isNotFound());
        mvc.perform(get("/api/analyses/{id}/export?format=xml", running)).andExpect(status().isBadRequest());
        mvc.perform(get("/api/analyses/{id}/export?verdict=SOME", running)).andExpect(status().isBadRequest());
    }

    @Test
    void AI_키가_없으면_설명_기능이_꺼져_있다() throws Exception {
        long analysisId = idOf(start(mvc, uploadId, null));
        long resultId = ((Number) JsonPath.read(awaitFinished(analysisId), "$.endpoints[0].id")).longValue();
        String url = "/api/analyses/" + analysisId + "/endpoints/" + resultId + "/explanation";

        mvc.perform(get(url)).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false))
                .andExpect(jsonPath("$.explanation").isEmpty());
        mvc.perform(post(url)).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_DISABLED"));
    }

    private MockMvc mvcAs(long userId) {
        var auth = UsernamePasswordAuthenticationToken.authenticated(
                new AuthUser(userId), null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        return MockMvcBuilders.webAppContextSetup(context)
                .apply(springSecurity())
                .defaultRequest(get("/").with(authentication(auth))
                        .cookie(new Cookie("XSRF-TOKEN", CSRF)).header("X-XSRF-TOKEN", CSRF))
                .build();
    }

    private long insertUpload(String status) {
        jdbc.update("INSERT INTO log_upload (project_id, filename, status, processed_lines, error_lines, range_start,"
                + " range_end, created_at) VALUES (?, 'a.jsonl', ?, 360, 0, ?, ?, NOW(3))",
                projectId, status, START, START.plusSeconds(1190));
        return jdbc.queryForObject("SELECT MAX(id) FROM log_upload", Long.class);
    }

    private static RequestLogJdbcRepository.Row row(Instant at, String method, String path, int latency) {
        return new RequestLogJdbcRepository.Row(at, method, path, method + " " + path, 200, latency, 500, null);
    }

    private static org.springframework.test.web.servlet.ResultActions start(MockMvc as, long uploadId, String json)
            throws Exception {
        var request = post("/api/uploads/{id}/analyses", uploadId);
        if (json != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(json);
        }
        return as.perform(request);
    }

    private static long idOf(org.springframework.test.web.servlet.ResultActions accepted) throws Exception {
        return ((Number) JsonPath.read(accepted.andReturn().getResponse().getContentAsString(), "$.id")).longValue();
    }

    private String awaitFinished(long analysisId) throws Exception {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(15));
        while (true) {
            String body = mvc.perform(get("/api/analyses/{id}", analysisId)).andReturn().getResponse()
                    .getContentAsString();
            String status = JsonPath.read(body, "$.status");
            if (status.equals("DONE") || status.equals("FAILED")) {
                return body;
            }
            if (Instant.now().isAfter(deadline)) {
                throw new AssertionError("분석이 끝나지 않음: " + body);
            }
            Thread.sleep(50);
        }
    }
}
