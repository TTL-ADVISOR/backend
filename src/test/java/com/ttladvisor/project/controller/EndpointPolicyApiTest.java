package com.ttladvisor.project.controller;

import com.ttladvisor.TestData;
import com.ttladvisor.TestcontainersConfiguration;
import com.ttladvisor.global.security.AuthUser;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import jakarta.servlet.http.Cookie;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** API 3-1, 3-2 엔드포인트 정책. 요청 방식(로그인 + CSRF 쿠키·헤더)은 ProjectApiTest와 같다. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class EndpointPolicyApiTest {

    private static final String CSRF = "test-csrf-token";

    @Autowired
    WebApplicationContext context;

    @Autowired
    JdbcTemplate jdbc;

    long ownerId;
    long otherId;
    long projectId;
    MockMvc mvc;

    @BeforeEach
    void setUp() {
        TestData.deleteAll(jdbc);
        ownerId = TestData.insertUser(jdbc, "policy-check-owner@example.test");
        otherId = TestData.insertUser(jdbc, "policy-check-other@example.test");
        projectId = insertProject(ownerId);
        mvc = mvcAs(ownerId, true);
    }

    // ---- 3-1, 3-2 성공 ----

    @Test
    void 정책이_없으면_빈_배열이다() throws Exception {
        mvc.perform(get(url(projectId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void 저장하면_요청_순서대로_돌려주고_목록에도_같은_값이_나온다() throws Exception {
        String body = """
                [
                  { "method": "GET", "pattern": "/products/:id", "maxStalenessSec": 60, "isCustomPattern": false },
                  { "method": "GET", "pattern": "/posts/:slug", "maxStalenessSec": null, "isCustomPattern": true },
                  { "method": "GET", "pattern": "/", "isCustomPattern": false }
                ]""";

        mvc.perform(put(url(projectId)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].id").isNumber())
                .andExpect(jsonPath("$[0].method").value("GET"))
                .andExpect(jsonPath("$[0].pattern").value("/products/:id"))
                .andExpect(jsonPath("$[0].maxStalenessSec").value(60))
                .andExpect(jsonPath("$[0].isCustomPattern").value(false))
                .andExpect(jsonPath("$[1].pattern").value("/posts/:slug"))
                .andExpect(jsonPath("$[1].maxStalenessSec").doesNotExist())
                .andExpect(jsonPath("$[1].isCustomPattern").value(true))
                .andExpect(jsonPath("$[2].pattern").value("/"));

        mvc.perform(get(url(projectId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[0].pattern").value("/products/:id"))
                .andExpect(jsonPath("$[1].pattern").value("/posts/:slug"))
                .andExpect(jsonPath("$[1].isCustomPattern").value(true))
                .andExpect(jsonPath("$[1].customPattern").doesNotExist())
                .andExpect(jsonPath("$[2].pattern").value("/"));
    }

    @Test
    void 저장은_전체_교체다() throws Exception {
        putPolicies(policy("/a/:id", 10, false) + "," + policy("/b/:id", 20, false)).andExpect(status().isOk());

        putPolicies(policy("/b/:id", 30, true) + "," + policy("/c", null, false))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        assertThat(jdbc.queryForList(
                "SELECT CONCAT(pattern, ' ', COALESCE(max_staleness_sec, '-'), ' ', is_custom_pattern) FROM endpoint_policy "
                        + "WHERE project_id = ? ORDER BY id", String.class, projectId))
                .containsExactly("/b/:id 30 1", "/c - 0");

        putPolicies("").andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));
        assertThat(policyCount(projectId)).isZero();
    }

    @Test
    void 다른_프로젝트의_정책은_건드리지_않는다() throws Exception {
        long otherProject = insertProject(ownerId);
        mvcAs(ownerId, true).perform(put(url(otherProject)).contentType(MediaType.APPLICATION_JSON)
                .content("[" + policy("/keep", 5, false) + "]")).andExpect(status().isOk());

        putPolicies("").andExpect(status().isOk());

        assertThat(policyCount(otherProject)).isEqualTo(1);
    }

    @Test
    void 패턴은_대소문자와_끝_슬래시를_구분한다() throws Exception {
        putPolicies(policy("/users/:id", null, false) + "," + policy("/Users/:id", null, false) + ","
                + policy("/users/:id/", null, false) + "," + policy("/café/:id", null, false) + ","
                + policy("/cafe/:id", null, false))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(5))
                .andExpect(jsonPath("$[1].pattern").value("/Users/:id"))
                .andExpect(jsonPath("$[3].pattern").value("/café/:id"));
    }

    @Test
    void 요청에_id가_있어도_무시하고_새로_저장한다() throws Exception {
        putPolicies("{\"id\": 999999, \"method\": \"GET\", \"pattern\": \"/a\", \"isCustomPattern\": false}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(org.hamcrest.Matchers.not(999999)));
    }

    @Test
    void 정책은_200개까지_저장할_수_있다() throws Exception {
        putPolicies(policies(200)).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(200));

        putPolicies(policies(201))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.details.policies").value("정책은 200개까지 저장할 수 있습니다."));
        assertThat(policyCount(projectId)).isEqualTo(200);
    }

    @Test
    void 같은_프로젝트에_동시에_저장해도_모두_성공하고_한_요청의_목록만_남는다() throws Exception {
        String listA = policies(30);
        String listB = IntStream.range(0, 30).map(i -> 29 - i).mapToObj(i -> policy("/p" + i + "/:id", 7, true))
                .collect(Collectors.joining(","));
        List<String> rowsA = IntStream.range(0, 30).mapToObj(i -> "/p" + i + "/:id -").toList();
        List<String> rowsB = IntStream.range(0, 30).map(i -> 29 - i).mapToObj(i -> "/p" + i + "/:id 7").toList();

        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<Integer>> results = new ArrayList<>();
            for (int i = 0; i < 16; i++) {
                String body = i % 2 == 0 ? listA : listB;
                results.add(pool.submit(() -> putPolicies(body).andReturn().getResponse().getStatus()));
            }
            for (Future<Integer> result : results) {
                assertThat(result.get(30, TimeUnit.SECONDS)).isEqualTo(200);
            }
        } finally {
            pool.shutdownNow();
        }

        List<String> rows = jdbc.queryForList(
                "SELECT CONCAT(pattern, ' ', COALESCE(max_staleness_sec, '-')) FROM endpoint_policy WHERE project_id = ? ORDER BY id",
                String.class, projectId);
        assertThat(rows).isIn(rowsA, rowsB);
    }

    // ---- 3-2 검증 실패 ----

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
        // 설명 | 원소 JSON | details 키
        "method 누락            | {\"pattern\":\"/a\",\"isCustomPattern\":false}                               | [0].method",
        "method 빈 값           | {\"method\":\"\",\"pattern\":\"/a\",\"isCustomPattern\":false}               | [0].method",
        "method POST           | {\"method\":\"POST\",\"pattern\":\"/a\",\"isCustomPattern\":false}           | [0].method",
        "method 소문자 get      | {\"method\":\"get\",\"pattern\":\"/a\",\"isCustomPattern\":false}            | [0].method",
        "pattern 누락           | {\"method\":\"GET\",\"isCustomPattern\":false}                               | [0].pattern",
        "pattern 슬래시 없음     | {\"method\":\"GET\",\"pattern\":\"a/:id\",\"isCustomPattern\":false}         | [0].pattern",
        "pattern 변수 형식       | {\"method\":\"GET\",\"pattern\":\"/a/:1x\",\"isCustomPattern\":false}        | [0].pattern",
        "pattern 변수 일부 구간  | {\"method\":\"GET\",\"pattern\":\"/f/:name.json\",\"isCustomPattern\":true}  | [0].pattern",
        "pattern 빈 구간        | {\"method\":\"GET\",\"pattern\":\"/a//b\",\"isCustomPattern\":false}         | [0].pattern",
        "pattern 쿼리           | {\"method\":\"GET\",\"pattern\":\"/a?x=1\",\"isCustomPattern\":false}        | [0].pattern",
        "pattern 공백           | {\"method\":\"GET\",\"pattern\":\"/a b\",\"isCustomPattern\":false}          | [0].pattern",
        "maxStalenessSec 0     | {\"method\":\"GET\",\"pattern\":\"/a\",\"maxStalenessSec\":0,\"isCustomPattern\":false}  | [0].maxStalenessSec",
        "maxStalenessSec 음수   | {\"method\":\"GET\",\"pattern\":\"/a\",\"maxStalenessSec\":-5,\"isCustomPattern\":false} | [0].maxStalenessSec",
        "isCustomPattern 누락   | {\"method\":\"GET\",\"pattern\":\"/a\"}                                      | [0].isCustomPattern",
        "원소가 null            | null                                                                        | [0]"
    })
    void 잘못된_값은_행_번호와_필드로_알려_준다(String name, String element, String key) throws Exception {
        putPolicies(element)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.details['" + key + "']").isString())
                .andExpect(jsonPath("$.details.length()").value(1));
    }

    @Test
    void 패턴은_255자까지다() throws Exception {
        String max = "/" + "a".repeat(254);
        putPolicies(policy(max, null, false)).andExpect(status().isOk());
        putPolicies(policy(max + "a", null, false))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details['[0].pattern']").value("패턴은 255자 이하여야 합니다."));
    }

    @Test
    void 같은_메서드와_패턴이_겹치면_뒤쪽_행에_알려_준다() throws Exception {
        putPolicies(policy("/a/:id", 10, false) + "," + policy("/b", null, false) + "," + policy("/a/:id", 20, true))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.length()").value(1))
                .andExpect(jsonPath("$.details['[2].pattern']").value("같은 메서드와 패턴의 정책이 이미 있습니다."));
    }

    @Test
    void 변수_이름만_다른_커스텀_패턴은_겹친다고_본다() throws Exception {
        putPolicies(policy("/posts/:slug", null, true) + "," + policy("/posts/:id", null, true))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details['[1].pattern']").value("변수 이름만 다른 커스텀 패턴이 이미 있습니다."));

        // 커스텀이 아닌 정책(자동 패턴의 허용 staleness)과는 겹쳐도 된다
        putPolicies(policy("/posts/:slug", null, true) + "," + policy("/posts/:id", 30, false))
                .andExpect(status().isOk());
    }

    @Test
    void 여러_행의_오류를_한_번에_모두_알려_준다() throws Exception {
        putPolicies("""
                {"method":"POST","pattern":"/a","isCustomPattern":false},
                {"method":"GET","pattern":"/ok","isCustomPattern":false},
                {"method":"GET","pattern":"bad","maxStalenessSec":0}""")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.details.length()").value(4))
                .andExpect(jsonPath("$.details['[0].method']").exists())
                .andExpect(jsonPath("$.details['[2].pattern']").exists())
                .andExpect(jsonPath("$.details['[2].maxStalenessSec']").exists())
                .andExpect(jsonPath("$.details['[2].isCustomPattern']").exists());
    }

    @Test
    void 검증에_실패하면_기존_정책은_그대로다() throws Exception {
        putPolicies(policy("/keep", 5, false)).andExpect(status().isOk());

        putPolicies(policy("/new", 5, false) + "," + policy("bad", 5, false)).andExpect(status().isBadRequest());

        mvc.perform(get(url(projectId)))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].pattern").value("/keep"));
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
        "{\"method\":\"GET\",\"pattern\":\"/a\",\"isCustomPattern\":false}",
        "[{\"method\":\"GET\",\"pattern\":\"/a\",\"maxStalenessSec\":\"abc\",\"isCustomPattern\":false}]",
        "[{\"method\":\"GET\",\"pattern\":\"/a\",\"maxStalenessSec\":1.5,\"isCustomPattern\":false}]",
        "[{\"method\":\"GET\",\"pattern\":\"/a\",\"maxStalenessSec\":3000000000,\"isCustomPattern\":false}]",
        "[{\"method\":\"GET\",\"pattern\":\"/a\",\"isCustomPattern\":\"yes\"}]",
        "[1, 2]",
        "null",
        "[",
    })
    void 배열이_아니거나_JSON_타입이_틀리면_400이다(String body) throws Exception {
        mvc.perform(put(url(projectId)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        assertThat(policyCount(projectId)).isZero();
    }

    @Test
    void 본문이_없으면_400이다() throws Exception {
        mvc.perform(put(url(projectId)).contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    // ---- 소유권·인증·CSRF ----

    @Test
    void 남의_프로젝트는_조회도_저장도_404이고_바뀌지_않는다() throws Exception {
        long othersProject = insertProject(otherId);
        jdbc.update("INSERT INTO endpoint_policy (project_id, method, pattern, is_custom_pattern) VALUES (?, 'GET', '/theirs', false)",
                othersProject);

        mvc.perform(get(url(othersProject)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROJECT_NOT_FOUND"))
                .andExpect(jsonPath("$.details.projectId").value(othersProject));
        mvc.perform(put(url(othersProject)).contentType(MediaType.APPLICATION_JSON).content("[]"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROJECT_NOT_FOUND"));
        // 틀린 값을 보내도 400이 아니라 404다 (검증보다 소유자 확인이 먼저)
        mvc.perform(put(url(othersProject)).contentType(MediaType.APPLICATION_JSON).content("[{\"method\":\"POST\"}]"))
                .andExpect(status().isNotFound());

        assertThat(jdbc.queryForList("SELECT pattern FROM endpoint_policy WHERE project_id = ?", String.class, othersProject))
                .containsExactly("/theirs");
    }

    @Test
    void 없는_프로젝트는_404다() throws Exception {
        mvc.perform(get(url(999999))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PROJECT_NOT_FOUND"));
        mvc.perform(put(url(999999)).contentType(MediaType.APPLICATION_JSON).content("[]"))
                .andExpect(status().isNotFound());
    }

    @Test
    void 로그인하지_않으면_401이다() throws Exception {
        MockMvc anonymous = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity())
                .defaultRequest(get("/").cookie(new Cookie("XSRF-TOKEN", CSRF)).header("X-XSRF-TOKEN", CSRF))
                .build();

        anonymous.perform(get(url(projectId)))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
        anonymous.perform(put(url(projectId)).contentType(MediaType.APPLICATION_JSON).content("[]"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHORIZED"));
    }

    @Test
    void CSRF_토큰이_없거나_다르면_403이고_저장되지_않는다() throws Exception {
        String body = "[" + policy("/a", null, false) + "]";

        mvcAs(ownerId, false).perform(put(url(projectId)).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_TOKEN_INVALID"));
        mvcAs(ownerId, false).perform(put(url(projectId)).contentType(MediaType.APPLICATION_JSON).content(body)
                        .cookie(new Cookie("XSRF-TOKEN", CSRF)).header("X-XSRF-TOKEN", "other-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_TOKEN_INVALID"));

        assertThat(policyCount(projectId)).isZero();
        // GET은 CSRF 검사 대상이 아니다
        mvcAs(ownerId, false).perform(get(url(projectId))).andExpect(status().isOk());
    }

    // ---- helpers ----

    private MockMvc mvcAs(long userId, boolean withCsrf) {
        var auth = UsernamePasswordAuthenticationToken.authenticated(
                new AuthUser(userId), null, List.of(new SimpleGrantedAuthority("ROLE_USER")));
        var defaults = get("/").with(authentication(auth));
        if (withCsrf) {
            defaults.cookie(new Cookie("XSRF-TOKEN", CSRF)).header("X-XSRF-TOKEN", CSRF);
        }
        return MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).defaultRequest(defaults).build();
    }

    private ResultActions putPolicies(String elements) throws Exception {
        return mvc.perform(put(url(projectId)).contentType(MediaType.APPLICATION_JSON).content("[" + elements + "]"));
    }

    private static String url(long projectId) {
        return "/api/projects/" + projectId + "/policies";
    }

    private static String policy(String pattern, Integer maxStalenessSec, boolean custom) {
        return "{\"method\":\"GET\",\"pattern\":\"%s\",\"maxStalenessSec\":%s,\"isCustomPattern\":%s}"
                .formatted(pattern, maxStalenessSec, custom);
    }

    private static String policies(int count) {
        return IntStream.range(0, count).mapToObj(i -> policy("/p" + i + "/:id", null, false))
                .collect(Collectors.joining(","));
    }

    private long insertProject(long owner) {
        jdbc.update("INSERT INTO project (owner_id, name, created_at) VALUES (?, 'p', NOW(3))", owner);
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    private int policyCount(long project) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM endpoint_policy WHERE project_id = ?", Integer.class, project);
    }
}
