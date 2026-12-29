package com.ttladvisor.analysis.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import com.sun.net.httpserver.HttpServer;
import com.ttladvisor.TestData;
import com.ttladvisor.TestcontainersConfiguration;
import com.ttladvisor.global.security.AuthUser;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.ObjectMapper;

/** AI 설명 (API 4-6, 4-7). Gemini 대신 이 테스트가 띄운 서버가 응답한다. */
@SpringBootTest(properties = {"app.ai.daily-limit-per-user=2", "app.ai.gemini.timeout=2s"})
@Import(TestcontainersConfiguration.class)
class ExplanationApiTest {

    private static final String CSRF = "test-csrf-token";
    private static final String URL = "/api/analyses/{a}/endpoints/{r}/explanation";
    private static final String PARAMS = "{\"candidateTtlsSec\":[60,300],\"excludedTtlsSec\":[],\"maxStaleRate\":0.01,"
            + "\"kneeRatio\":0.9,\"minRequestCount\":100,\"minHitRate\":0.1,\"invalidateOnWrite\":true,\"policies\":[]}";
    private static final String GOOD = "TTL 5분이면 히트율이 91%예요.";

    private static final AtomicInteger CALLS = new AtomicInteger();
    private static volatile int geminiStatus;
    private static volatile String summary;
    private static volatile String rawBody;
    private static volatile long delayMs;
    private static volatile CountDownLatch entered;
    private static volatile CountDownLatch release;
    private static volatile String lastRequest;
    private static volatile String lastKey;
    private static final HttpServer GEMINI = startGemini();

    @Autowired
    WebApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    MockMvc mvc;
    MockMvc otherMvc;
    long analysisId;
    long resultId;

    @DynamicPropertySource
    static void gemini(DynamicPropertyRegistry registry) {
        registry.add("app.ai.gemini.api-key", () -> "test-gemini-key");
        registry.add("app.ai.gemini.base-url", () -> "http://127.0.0.1:" + GEMINI.getAddress().getPort());
    }

    @AfterAll
    static void stop() {
        GEMINI.stop(0);
    }

    @BeforeEach
    void setUp() {
        CALLS.set(0);
        geminiStatus = 200;
        summary = GOOD;
        rawBody = null;
        delayMs = 0;
        entered = null;
        release = null;
        TestData.deleteAll(jdbc);
        long owner = TestData.insertUser(jdbc, "owner@example.com");
        mvc = mvcAs(owner);
        otherMvc = mvcAs(TestData.insertUser(jdbc, "other@example.com"));
        jdbc.update("INSERT INTO project (owner_id, name, created_at) VALUES (?, '비밀 프로젝트', NOW(3))", owner);
        jdbc.update("INSERT INTO log_upload (project_id, filename, status, processed_lines, error_lines, created_at)"
                + " SELECT id, 'secret.jsonl', 'PARSED', 1, 0, NOW(3) FROM project");
        jdbc.update("INSERT INTO analysis (upload_id, status, params, created_at) SELECT id, 'DONE', ?, NOW(3)"
                + " FROM log_upload", PARAMS);
        analysisId = jdbc.queryForObject("SELECT id FROM analysis", Long.class);
        resultId = insertResult("/products/:id");
    }

    @Test
    void 설명을_만들어_저장하고_다시_부르지_않는다() throws Exception {
        mvc.perform(get(URL, analysisId, resultId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.explanation").isEmpty());
        assertThat(CALLS).hasValue(0);

        create(resultId).andExpect(status().isOk())
                .andExpect(jsonPath("$.explanation.summary").value(GOOD))
                .andExpect(jsonPath("$.explanation.model").value("gemini-3.8-flash"));
        create(resultId).andExpect(status().isOk());
        mvc.perform(get(URL, analysisId, resultId)).andExpect(jsonPath("$.explanation.summary").value(GOOD));

        assertThat(CALLS).hasValue(1);
    }

    @Test
    void 집계_값만_보내고_키는_헤더로_보낸다() throws Exception {
        create(resultId).andExpect(status().isOk());

        assertThat(lastKey).isEqualTo("test-gemini-key");
        assertThat((String) JsonPath.read(lastRequest, "$.model")).isEqualTo("gemini-3.8-flash");
        assertThat((Boolean) JsonPath.read(lastRequest, "$.store")).isFalse();
        assertThat((String) JsonPath.read(lastRequest, "$.input"))
                .contains("GET /products/:id", "추천 TTL: 5분(300초)", "5분(300초): 히트율 91%, 오래된 응답 0.4%");
        assertThat(lastRequest).doesNotContain("비밀 프로젝트", "secret.jsonl", "owner@example.com", "test-gemini-key");
    }

    @Test
    void 분석과_다른_숫자를_쓰면_한_번_더_시도하고_저장하지_않는다() throws Exception {
        summary = "TTL 10분이면 히트율이 99%예요.";

        create(resultId).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_UNAVAILABLE"));

        assertThat(CALLS).hasValue(2);
        assertThat(savedCount()).isZero();
    }

    @Test
    void 제공자_한도와_장애를_구분하고_분석_결과는_그대로_보인다() throws Exception {
        geminiStatus = 429;
        create(resultId).andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("AI_RATE_LIMITED"));
        geminiStatus = 500;
        create(resultId).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("AI_UNAVAILABLE"));
        geminiStatus = 200;
        for (String body : List.of("not json", "{}", "{\"status\":\"incomplete\",\"steps\":[]}")) {
            rawBody = body;
            create(resultId).andExpect(status().isServiceUnavailable());
        }
        rawBody = null;
        delayMs = 3000;
        create(resultId).andExpect(status().isServiceUnavailable());

        mvc.perform(get("/api/analyses/{a}/endpoints/{r}", analysisId, resultId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recommendedTtlSec").value(300));
        assertThat(savedCount()).isZero();
    }

    @Test
    void 사용자별_하루_한도를_넘으면_429고_만든_설명은_볼_수_있다() throws Exception {
        create(resultId).andExpect(status().isOk());
        create(insertResult("/b")).andExpect(status().isOk());

        create(insertResult("/c")).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("AI_DAILY_LIMIT_EXCEEDED"))
                .andExpect(jsonPath("$.details.limit").value(2));
        create(resultId).andExpect(status().isOk());
        assertThat(CALLS).hasValue(2);

        jdbc.update("UPDATE endpoint_explanation SET created_at = created_at - INTERVAL 25 HOUR");
        create(insertResult("/d")).andExpect(status().isOk());
    }

    @Test
    void 만드는_동안_또_누르면_409고_한_번만_부른다() throws Exception {
        entered = new CountDownLatch(1);
        release = new CountDownLatch(1);
        var first = CompletableFuture.supplyAsync(() -> {
            try {
                return create(resultId).andReturn().getResponse().getStatus();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        assertThat(entered.await(5, TimeUnit.SECONDS)).isTrue();

        create(resultId).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("RESOURCE_BUSY"));
        release.countDown();

        assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo(200);
        assertThat(CALLS).hasValue(1);
    }

    @Test
    void 남의_분석과_다른_분석의_결과는_404다() throws Exception {
        otherMvc.perform(get(URL, analysisId, resultId)).andExpect(status().isNotFound());
        otherMvc.perform(post(URL, analysisId, resultId)).andExpect(status().isNotFound());
        mvc.perform(post(URL, analysisId, resultId + 999)).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ENDPOINT_RESULT_NOT_FOUND"));
        assertThat(CALLS).hasValue(0);
    }

    private ResultActions create(long id) throws Exception {
        return mvc.perform(post(URL, analysisId, id));
    }

    private int savedCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM endpoint_explanation", Integer.class);
    }

    private long insertResult(String pattern) {
        jdbc.update("INSERT INTO endpoint_result (analysis_id, method, pattern, request_count, unique_keys, write_ratio,"
                + " recommended_ttl_sec, expected_hit_rate, verdict, reason) VALUES (?, 'GET', ?, 2400, 31, 0.02, 300,"
                + " 0.91, 'CACHE', '최대 히트율의 90%에 도달')", analysisId, pattern);
        long id = jdbc.queryForObject("SELECT MAX(id) FROM endpoint_result", Long.class);
        jdbc.update("INSERT INTO ttl_sim_point (endpoint_result_id, ttl_sec, hit_rate, stale_rate, saved_backend_ms,"
                + " peak_memory_bytes) VALUES (?, 300, 0.91, 0.004, 1, 1)", id);
        return id;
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

    private static HttpServer startGemini() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.setExecutor(Executors.newCachedThreadPool(r -> {
                Thread thread = new Thread(r);
                thread.setDaemon(true);
                return thread;
            }));
            server.createContext("/v1beta/interactions", exchange -> {
                CALLS.incrementAndGet();
                lastKey = exchange.getRequestHeaders().getFirst("x-goog-api-key");
                lastRequest = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                try {
                    if (entered != null) {
                        entered.countDown();
                        release.await(5, TimeUnit.SECONDS);
                    }
                    Thread.sleep(delayMs);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                byte[] body = (rawBody != null ? rawBody : completed()).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(geminiStatus, body.length);
                try (OutputStream out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String completed() {
        ObjectMapper mapper = new ObjectMapper();
        String text = mapper.writeValueAsString(Map.of("summary", summary, "reasoning", "짧은 TTL로도 충분해요.",
                "caution", "데이터가 바뀌면 캐시를 지워 주세요."));
        return mapper.writeValueAsString(Map.of("status", "completed", "steps", List.of(
                Map.of("type", "thought"),
                Map.of("type", "model_output", "content", List.of(Map.of("type", "text", "text", text))))));
    }
}
