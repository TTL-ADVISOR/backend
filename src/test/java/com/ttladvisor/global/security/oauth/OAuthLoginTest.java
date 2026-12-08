package com.ttladvisor.global.security.oauth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.sun.net.httpserver.HttpServer;
import com.ttladvisor.TestData;
import com.ttladvisor.TestcontainersConfiguration;
import jakarta.servlet.http.Cookie;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterAll;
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
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * 소셜 로그인 (API 0-5). GitHub 대신 이 테스트가 띄운 서버가 토큰·사용자·이메일을 준다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OAuthLoginTest {

    private static final HttpServer GITHUB = startGithub();
    private static volatile String userJson;
    private static volatile String emailsJson;

    @Autowired
    MockMvc mvc;

    @Autowired
    JdbcTemplate jdbc;

    @DynamicPropertySource
    static void providers(DynamicPropertyRegistry registry) {
        String github = "http://127.0.0.1:" + GITHUB.getAddress().getPort();
        registry.add("app.oauth.github.client-id", () -> "test-github-id");
        registry.add("app.oauth.github.client-secret", () -> "test-github-secret");
        registry.add("app.oauth.github.token-uri", () -> github + "/token");
        registry.add("app.oauth.github.user-info-uri", () -> github + "/user");
        registry.add("app.oauth.github.emails-uri", () -> github + "/emails");
        registry.add("app.oauth.google.client-id", () -> "test-google-id");
        registry.add("app.oauth.google.client-secret", () -> "test-google-secret");
    }

    @AfterAll
    static void stop() {
        GITHUB.stop(0);
    }

    @BeforeEach
    void clean() {
        TestData.deleteAll(jdbc);
        userJson = "{\"id\":4242,\"login\":\"octo\",\"name\":\"옥토 캣\",\"email\":\"public@other.test\"}";
        emailsJson = """
                [{"email":"second@example.test","primary":false,"verified":true},
                 {"email":"Octo@Example.test","primary":true,"verified":true}]""";
    }

    @Test
    void 켠_제공자를_알려준다() throws Exception {
        mvc.perform(get("/api/auth/oauth2/providers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.providers[0]").value("google"))
                .andExpect(jsonPath("$.providers[1]").value("github"));
    }

    @Test
    void 시작하면_state와_콜백_주소를_담아_제공자로_보낸다() throws Exception {
        MockHttpServletResponse response = send(get("/api/auth/oauth2/authorization/google"), null);

        assertThat(response.getStatus()).isEqualTo(302);
        assertThat(response.getRedirectedUrl())
                .startsWith("https://accounts.google.com/")
                .contains("state=")
                .contains("redirect_uri=http://localhost/api/auth/oauth2/callback/google");
    }

    @Test
    void 없는_제공자는_404다() throws Exception {
        mvc.perform(get("/api/auth/oauth2/authorization/kakao"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void 처음_로그인하면_인증된_기본_이메일로_가입하고_가려던_화면으로_보낸다() throws Exception {
        Result result = login("/projects/3?tab=a");

        assertThat(result.location).isEqualTo("/projects/3?tab=a");
        mvc.perform(get("/api/auth/me").cookie(result.session))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("옥토 캣"))
                .andExpect(jsonPath("$.email").value("octo@example.test"))
                .andExpect(jsonPath("$.company").doesNotExist());
        mvc.perform(get("/api/projects").cookie(result.session)).andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT password_hash FROM users", String.class)).isNull();
        assertThat(jdbc.queryForObject("SELECT provider_user_id FROM oauth_account", String.class)).isEqualTo("4242");
    }

    @Test
    void 다시_로그인하면_이메일이_바뀌어도_같은_회원이다() throws Exception {
        login(null);
        emailsJson = "[{\"email\":\"changed@example.test\",\"primary\":true,\"verified\":true}]";

        Result again = login(null);

        assertThat(again.location).isEqualTo("/");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class)).isEqualTo(1);
    }

    @Test
    void 같은_이메일의_회원이_있으면_합치지_않고_로그인시키지_않는다() throws Exception {
        jdbc.update("INSERT INTO users (name, email, password_hash, created_at) VALUES (?,?,?,NOW(3))",
                "기존", "octo@example.test", "hash");

        Result result = login("/projects");

        assertThat(result.location).isEqualTo("/login?error=EMAIL_ALREADY_REGISTERED");
        mvc.perform(get("/api/projects").cookie(result.session)).andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM oauth_account", Integer.class)).isZero();
    }

    @Test
    void 인증된_기본_이메일이_없으면_실패한다() throws Exception {
        emailsJson = "[{\"email\":\"octo@example.test\",\"primary\":true,\"verified\":false}]";

        Result result = login(null);

        assertThat(result.location).isEqualTo("/login?error=OAUTH_EMAIL_UNVERIFIED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class)).isZero();
    }

    @Test
    void 사용자가_취소하면_OAUTH_FAILED다() throws Exception {
        Started started = start(null);

        MockHttpServletResponse response = send(get("/api/auth/oauth2/callback/github")
                .queryParam("error", "access_denied").queryParam("state", started.state), started.session);

        assertThat(response.getRedirectedUrl()).isEqualTo("/login?error=OAUTH_FAILED");
    }

    @Test
    void state가_다르면_로그인하지_않는다() throws Exception {
        Started started = start(null);

        MockHttpServletResponse response = send(get("/api/auth/oauth2/callback/github")
                .queryParam("code", "abc").queryParam("state", "forged"), started.session);

        assertThat(response.getRedirectedUrl()).isEqualTo("/login?error=OAUTH_FAILED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM users", Integer.class)).isZero();
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://evil.test", "//evil.test", "/\\evil.test", "/\t/evil.test", "projects"})
    void 바깥_주소로는_보내지_않는다(String next) throws Exception {
        assertThat(login(next).location).isEqualTo("/");
    }

    // ---- 도우미 ----

    private record Started(Cookie session, String state) {
    }

    private record Result(Cookie session, String location) {
    }

    private Started start(String next) throws Exception {
        MockHttpServletRequestBuilder request = get("/api/auth/oauth2/authorization/github");
        if (next != null) {
            request.queryParam("next", next);
        }
        MockHttpServletResponse response = send(request, null);
        String state = UriComponentsBuilder.fromUri(URI.create(response.getRedirectedUrl())).build()
                .getQueryParams().getFirst("state");
        return new Started(response.getCookie("SESSION"), URLDecoder.decode(state, StandardCharsets.UTF_8));
    }

    private Result login(String next) throws Exception {
        Started started = start(next);
        MockHttpServletResponse response = send(get("/api/auth/oauth2/callback/github")
                .queryParam("code", "abc").queryParam("state", started.state), started.session);
        Cookie session = response.getCookie("SESSION") != null ? response.getCookie("SESSION") : started.session;
        return new Result(session, response.getRedirectedUrl());
    }

    private MockHttpServletResponse send(MockHttpServletRequestBuilder request, Cookie session) throws Exception {
        if (session != null) {
            request.cookie(session);
        }
        return mvc.perform(request).andReturn().getResponse();
    }

    private static HttpServer startGithub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            server.createContext("/token", exchange -> reply(exchange.getResponseHeaders(), exchange,
                    "{\"access_token\":\"t\",\"token_type\":\"bearer\",\"scope\":\"read:user,user:email\"}"));
            server.createContext("/user", exchange -> reply(exchange.getResponseHeaders(), exchange, userJson));
            server.createContext("/emails", exchange -> reply(exchange.getResponseHeaders(), exchange, emailsJson));
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void reply(com.sun.net.httpserver.Headers headers, com.sun.net.httpserver.HttpExchange exchange,
                              String json) throws IOException {
        byte[] body = json.getBytes(StandardCharsets.UTF_8);
        headers.add("Content-Type", MediaType.APPLICATION_JSON_VALUE);
        exchange.sendResponseHeaders(200, body.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(body);
        }
    }
}
