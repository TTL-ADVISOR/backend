package com.ttladvisor.upload.service;

import com.ttladvisor.upload.service.PathNormalizer.CustomPattern;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PathNormalizerTest {

    private static final PathNormalizer AUTO = PathNormalizer.autoOnly();

    private static PathNormalizer withCustom(String... patterns) {
        List<CustomPattern> custom = new ArrayList<>();
        for (String pattern : patterns) {
            custom.add(new CustomPattern("GET", pattern));
        }
        return new PathNormalizer(custom);
    }

    @Nested
    class 자동_규칙 {

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
            "/users/123                  | /users/:id",
            "/users/0                    | /users/:id",
            "/users/007                  | /users/:id",
            "/orders/123/items/45        | /orders/:id/items/:id",
            "/users/12345678901234567890 | /users/:id",
            "/v1/users                   | /v1/users",
            "/users/me                   | /users/me"
        })
        void 숫자만으로_된_구간은_id다(String path, String expected) {
            assertThat(AUTO.normalize("GET", path)).isEqualTo(expected);
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
            "/users/123abc       | /users/123abc",
            "/users/abc123       | /users/abc123",
            "/users/v2           | /users/v2",
            "/users/-1           | /users/-1",
            "/users/1.5          | /users/1.5",
            "/users/1e3          | /users/1e3",
            "/files/123.json     | /files/123.json",
            "/users/%31%32       | /users/%31%32",
            "/users/１２３         | /users/１２３"
        })
        void 숫자와_다른_글자가_섞이면_그대로_둔다(String path, String expected) {
            assertThat(AUTO.normalize("GET", path)).isEqualTo(expected);
        }

        @ParameterizedTest
        @ValueSource(strings = {
            "/items/123e4567-e89b-12d3-a456-426614174000",
            "/items/123E4567-E89B-12D3-A456-426614174000",
            "/items/00000000-0000-0000-0000-000000000000"
        })
        void UUID는_대소문자와_버전에_관계없이_uuid다(String path) {
            assertThat(AUTO.normalize("GET", path)).isEqualTo("/items/:uuid");
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
            // 하이픈 위치가 틀리거나 길이가 다르면 UUID가 아니다
            "/items/123e4567e-89b-12d3-a456-42661417400  | /items/123e4567e-89b-12d3-a456-42661417400",
            "/items/123e4567-e89b-12d3-a456-4266141740   | /items/123e4567-e89b-12d3-a456-4266141740",
            "/items/123e4567-e89b-12d3-a456-4266141740000 | /items/123e4567-e89b-12d3-a456-4266141740000",
            "/items/g23e4567-e89b-12d3-a456-426614174000 | /items/g23e4567-e89b-12d3-a456-426614174000",
            // 하이픈 없는 32자 UUID는 hex 규칙으로 :hash
            "/items/123e4567e89b12d3a456426614174000     | /items/:hash"
        })
        void UUID_모양이_아니면_uuid가_아니다(String path, String expected) {
            assertThat(AUTO.normalize("GET", path)).isEqualTo(expected);
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
            "/blobs/0123456789abcdef                         | /blobs/:hash",
            "/blobs/0123456789ABCDEF                         | /blobs/:hash",
            "/blobs/0123456789AbCdEf                         | /blobs/:hash",
            "/blobs/deadbeefdeadbeef                         | /blobs/:hash",
            "/blobs/e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855 | /blobs/:hash",
            "/blobs/0123456789abcde                          | /blobs/0123456789abcde",
            "/blobs/deadbeefdeadbee                          | /blobs/deadbeefdeadbee",
            "/blobs/0123456789abcdeg                         | /blobs/0123456789abcdeg"
        })
        void 열여섯자_이상_hex는_hash이고_열다섯자는_그대로다(String path, String expected) {
            assertThat(AUTO.normalize("GET", path)).isEqualTo(expected);
        }

        @Test
        void 숫자만으로_된_열여섯자_이상_값은_hash가_아니라_id다() {
            assertThat(AUTO.normalize("GET", "/orders/1234567890123456")).isEqualTo("/orders/:id");
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
            "/users/123?lang=ko      | /users/:id",
            "/users/123?             | /users/:id",
            "/search?q=123           | /search",
            "/?a=1                   | /"
        })
        void 쿼리는_버린다(String path, String expected) {
            assertThat(AUTO.normalize("GET", path)).isEqualTo(expected);
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
            "/                | /",
            "/users/          | /users/",
            "/users/123/      | /users/:id/",
            "/users//123      | /users//:id",
            "//               | //"
        })
        void 루트와_끝_슬래시와_빈_구간은_그대로_둔다(String path, String expected) {
            assertThat(AUTO.normalize("GET", path)).isEqualTo(expected);
        }

        @Test
        void 고정_구간의_대소문자는_바꾸지_않는다() {
            assertThat(AUTO.normalize("GET", "/Users/123")).isEqualTo("/Users/:id");
        }

        @Test
        void 메서드는_자동_규칙에_영향을_주지_않는다() {
            assertThat(AUTO.normalize("PUT", "/users/123")).isEqualTo("/users/:id");
        }
    }

    @Nested
    class 커스텀_패턴 {

        @Test
        void 맞는_커스텀_패턴이_있으면_자동_규칙보다_우선한다() {
            PathNormalizer normalizer = withCustom("/posts/:slug", "/v1/reports/:year");

            assertThat(normalizer.normalize("GET", "/posts/hello-world")).isEqualTo("/posts/:slug");
            // 자동 규칙이면 :id가 되었을 값도 커스텀 패턴을 따른다
            assertThat(normalizer.normalize("GET", "/posts/123")).isEqualTo("/posts/:slug");
            assertThat(normalizer.normalize("GET", "/v1/reports/2026?format=csv")).isEqualTo("/v1/reports/:year");
        }

        @Test
        void 변수가_없는_커스텀_패턴은_자동_치환을_막는다() {
            PathNormalizer normalizer = withCustom("/v1/2026/summary");

            assertThat(normalizer.normalize("GET", "/v1/2026/summary")).isEqualTo("/v1/2026/summary");
            assertThat(normalizer.normalize("GET", "/v1/2025/summary")).isEqualTo("/v1/:id/summary");
        }

        @Test
        void 맞지_않으면_자동_규칙으로_돌아간다() {
            PathNormalizer normalizer = withCustom("/posts/:slug");

            assertThat(normalizer.normalize("GET", "/users/1")).isEqualTo("/users/:id");
            // 구간 수가 다르면 맞지 않는다
            assertThat(normalizer.normalize("GET", "/posts/1/comments")).isEqualTo("/posts/:id/comments");
            assertThat(normalizer.normalize("GET", "/posts")).isEqualTo("/posts");
        }

        @Test
        void 고정_구간은_대소문자와_퍼센트_인코딩까지_같아야_맞는다() {
            PathNormalizer normalizer = withCustom("/posts/:slug", "/%EA%B8%80/:slug");

            assertThat(normalizer.normalize("GET", "/Posts/abc")).isEqualTo("/Posts/abc");
            assertThat(normalizer.normalize("GET", "/%EA%B8%80/abc")).isEqualTo("/%EA%B8%80/:slug");
            assertThat(normalizer.normalize("GET", "/%ea%b8%80/abc")).isEqualTo("/%ea%b8%80/abc");
        }

        @Test
        void 변수는_비어_있지_않은_구간_하나와만_맞는다() {
            PathNormalizer normalizer = withCustom("/posts/:slug");

            assertThat(normalizer.normalize("GET", "/posts/")).isEqualTo("/posts/");
            assertThat(normalizer.normalize("GET", "/posts/a/b")).isEqualTo("/posts/a/b");
        }

        @Test
        void 끝_슬래시는_구분한다() {
            PathNormalizer normalizer = withCustom("/posts/:slug");
            assertThat(normalizer.normalize("GET", "/posts/abc/")).isEqualTo("/posts/abc/");

            PathNormalizer withSlash = withCustom("/posts/:slug/");
            assertThat(withSlash.normalize("GET", "/posts/abc/")).isEqualTo("/posts/:slug/");
            assertThat(withSlash.normalize("GET", "/posts/abc")).isEqualTo("/posts/abc");
        }

        @Test
        void 루트_패턴은_루트와만_맞는다() {
            PathNormalizer normalizer = withCustom("/", "/:page");

            assertThat(normalizer.normalize("GET", "/")).isEqualTo("/");
            assertThat(normalizer.normalize("GET", "/?a=1")).isEqualTo("/");
            assertThat(normalizer.normalize("GET", "/about")).isEqualTo("/:page");
        }

        @Test
        void 메서드가_대소문자까지_같은_커스텀_패턴만_쓴다() {
            PathNormalizer normalizer = new PathNormalizer(List.of(new CustomPattern("GET", "/posts/:slug")));

            assertThat(normalizer.normalize("GET", "/posts/abc")).isEqualTo("/posts/:slug");
            assertThat(normalizer.normalize("POST", "/posts/abc")).isEqualTo("/posts/abc");
            assertThat(normalizer.normalize("get", "/posts/abc")).isEqualTo("/posts/abc");
        }

        @Test
        void 고정_구간에_콜론이_중간에_있어도_된다() {
            PathNormalizer normalizer = withCustom("/v1/:name/docs:batchGet");

            assertThat(normalizer.normalize("GET", "/v1/projects/docs:batchGet")).isEqualTo("/v1/:name/docs:batchGet");
        }
    }

    @Nested
    class 커스텀_패턴_우선순위 {

        @Test
        void 변수가_적은_패턴이_이긴다() {
            PathNormalizer normalizer = withCustom("/posts/:slug", "/posts/new");

            assertThat(normalizer.normalize("GET", "/posts/new")).isEqualTo("/posts/new");
            assertThat(normalizer.normalize("GET", "/posts/old")).isEqualTo("/posts/:slug");
        }

        @Test
        void 변수가_더_많으면_앞쪽이_고정이어도_진다() {
            // /en/:section/:page(변수 2개)보다 /:lang/docs/intro(변수 1개)가 먼저다
            PathNormalizer normalizer = withCustom("/en/:section/:page", "/:lang/docs/intro");

            assertThat(normalizer.normalize("GET", "/en/docs/intro")).isEqualTo("/:lang/docs/intro");
            assertThat(normalizer.normalize("GET", "/en/docs/setup")).isEqualTo("/en/:section/:page");
        }

        @Test
        void 변수_수가_같으면_왼쪽부터_먼저_고정_구간이_나오는_패턴이_이긴다() {
            PathNormalizer normalizer = withCustom("/users/:id/profile", "/users/me/:tab");

            assertThat(normalizer.normalize("GET", "/users/me/profile")).isEqualTo("/users/me/:tab");
            assertThat(normalizer.normalize("GET", "/users/42/profile")).isEqualTo("/users/:id/profile");
        }

        @Test
        void 변수_이름만_다르면_사전_순으로_앞선_패턴이_이긴다() {
            PathNormalizer normalizer = withCustom("/posts/:slug", "/posts/:id");

            assertThat(normalizer.normalize("GET", "/posts/abc")).isEqualTo("/posts/:id");
        }

        @Test
        void 결과는_등록_순서와_관계없다() {
            List<String> patterns = new ArrayList<>(List.of(
                    "/a/:x/:y", "/a/b/:y", "/:w/b/c", "/a/:x/c", "/a/b/c", "/:p/:q/:r"));
            List<String> paths = List.of("/a/b/c", "/a/b/z", "/a/z/c", "/z/b/c", "/a/z/z", "/z/z/z");
            List<String> expected = List.of("/a/b/c", "/a/b/:y", "/a/:x/c", "/:w/b/c", "/a/:x/:y", "/:p/:q/:r");

            for (int seed = 0; seed < 20; seed++) {
                Collections.shuffle(patterns, new Random(seed));
                PathNormalizer normalizer = withCustom(patterns.toArray(String[]::new));
                for (int i = 0; i < paths.size(); i++) {
                    assertThat(normalizer.normalize("GET", paths.get(i)))
                            .as("seed %d, path %s", seed, paths.get(i))
                            .isEqualTo(expected.get(i));
                }
            }
        }
    }

    @Nested
    class 패턴_형식_검사 {

        @ParameterizedTest
        @ValueSource(strings = {
            "/", "/users", "/users/", "/users/:id", "/users/:id/", "/posts/:slug/comments/:commentId",
            "/:_private", "/:a1_b2", "/a/:id/b/:id", "/v1/docs:batchGet", "/%EA%B8%80/:slug", "/상품/:id",
            "/a.b-c_d~e!$&'()*+,;=@"
        })
        void 올바른_패턴(String pattern) {
            assertThatCode(() -> PathNormalizer.validatePattern(pattern)).doesNotThrowAnyException();
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
            "users/:id         | /로 시작",
            "/users//:id       | 빈 구간",
            "//                | 빈 구간",
            "/users/:          | :이름",
            "/users/:1id       | :이름",
            "/users/:id-x      | :이름",
            "/users/:이름       | :이름",
            "/users/::id       | :이름",
            "/files/:name.json | :이름",
            "/users?id=1       | 쿼리",
            "/users#top        | 프래그먼트"
        })
        void 잘못된_패턴은_이유와_함께_거절한다(String pattern, String reason) {
            assertThatThrownBy(() -> PathNormalizer.validatePattern(pattern))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining(reason);
        }

        @ParameterizedTest
        @ValueSource(strings = {"/users /:id", "/users/\t", "/a b", "/a\u0001b", "/a　b"})
        void 공백과_제어_문자는_거절한다(String pattern) {
            assertThatThrownBy(() -> PathNormalizer.validatePattern(pattern))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("공백");
        }

        @Test
        void 비었거나_null이면_거절한다() {
            assertThatThrownBy(() -> PathNormalizer.validatePattern("")).hasMessageContaining("입력");
            assertThatThrownBy(() -> PathNormalizer.validatePattern(null)).hasMessageContaining("입력");
        }

        @Test
        void 길이는_255자까지다() {
            String max = "/" + "a".repeat(PathNormalizer.MAX_PATTERN_LENGTH - 1);
            assertThatCode(() -> PathNormalizer.validatePattern(max)).doesNotThrowAnyException();
            assertThatThrownBy(() -> PathNormalizer.validatePattern(max + "a")).hasMessageContaining("255자");
        }

        @Test
        void 잘못된_커스텀_패턴으로는_만들_수_없다() {
            assertThatThrownBy(() -> withCustom("/ok/:id", "/bad//x"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Nested
    class 입력_검사 {

        @Test
        void 경로가_슬래시로_시작하지_않으면_거절한다() {
            assertThatThrownBy(() -> AUTO.normalize("GET", "users/1")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> AUTO.normalize("GET", "")).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(() -> AUTO.normalize("GET", "?a=1")).isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        void null은_거절한다() {
            assertThatThrownBy(() -> AUTO.normalize(null, "/a")).isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> AUTO.normalize("GET", null)).isInstanceOf(NullPointerException.class);
            assertThatThrownBy(() -> new CustomPattern("GET", null)).isInstanceOf(NullPointerException.class);
        }

        @Test
        void 같은_인스턴스를_여러_번_써도_결과가_같다() {
            PathNormalizer normalizer = withCustom("/posts/:slug");
            for (int i = 0; i < 3; i++) {
                assertThat(normalizer.normalize("GET", "/posts/a")).isEqualTo("/posts/:slug");
                assertThat(normalizer.normalize("GET", "/users/1")).isEqualTo("/users/:id");
            }
        }
    }
}
