package com.ttladvisor.upload.service;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 요청 경로를 분석 단위인 패턴으로 바꾼다 (docs/DESIGN.md 3장 "경로 정규화 규칙").
 *
 * <pre>{@code
 * PathNormalizer normalizer = new PathNormalizer(List.of(new CustomPattern("GET", "/posts/:slug")));
 * normalizer.normalize("GET", "/users/123?lang=ko"); // "/users/:id"
 * normalizer.normalize("GET", "/posts/hello-world"); // "/posts/:slug"
 * }</pre>
 *
 * <ul>
 *   <li>쿼리({@code ?} 뒤)는 버린다. 경로는 디코딩하지 않고 {@code /}로 나눈 구간(세그먼트)마다 판단한다</li>
 *   <li>커스텀 패턴 중 맞는 것이 있으면 그 패턴 문자열을 그대로 돌려준다. 여러 개가 맞으면 {@link #PRIORITY} 순서</li>
 *   <li>없으면 자동 규칙: 숫자만 → {@code :id}, UUID → {@code :uuid}, 16자 이상 hex → {@code :hash}, 나머지는 그대로</li>
 *   <li>끝 슬래시와 빈 구간({@code //})은 그대로 둔다. {@code /users/1}과 {@code /users/1/}은 다른 패턴이다</li>
 * </ul>
 *
 * <p>상태가 없는 불변 객체다. 분석 한 번에 하나 만들어 모든 요청 로그에 쓴다 (스레드 안전).
 * 커스텀 패턴은 생성자에서 한 번 검사·컴파일하고, 메서드와 구간 수로 묶어 두어 요청마다 후보만 비교한다.
 */
public final class PathNormalizer {

    /** {@code endpoint_policy.pattern} 컬럼 길이. */
    public static final int MAX_PATTERN_LENGTH = 255;

    static final String ID = ":id";
    static final String UUID = ":uuid";
    static final String HASH = ":hash";
    static final int MIN_HASH_LENGTH = 16;

    private static final int UUID_LENGTH = 36;

    /**
     * 같은 경로에 커스텀 패턴이 여러 개 맞을 때의 우선순위 (앞이 이긴다).
     * <ol>
     *   <li>변수가 적은 패턴 ({@code /posts/new}가 {@code /posts/:slug}보다 먼저)</li>
     *   <li>변수 수가 같으면 왼쪽부터 보아 먼저 고정 문자열이 나오는 패턴
     *       ({@code /users/me/:tab}이 {@code /users/:id/profile}보다 먼저)</li>
     *   <li>그래도 같으면 (변수 이름만 다름) 패턴 문자열 사전 순. 결과가 입력 순서에 따라 바뀌지 않게 한다</li>
     * </ol>
     * 맞는 패턴끼리는 구간 수가 항상 같으므로 2번은 같은 위치끼리 비교한다.
     */
    static final Comparator<Compiled> PRIORITY = Comparator
            .comparingInt(Compiled::variableCount)
            .thenComparing(PathNormalizer::compareLiteralFirst)
            .thenComparing(Compiled::pattern);

    private static final PathNormalizer AUTO_ONLY = new PathNormalizer(List.of());

    /** 키: "메서드 구간수". 값: 우선순위 순으로 정렬한 후보. */
    private final Map<String, List<Compiled>> customByShape;

    /**
     * @param customPatterns 사용자가 등록한 커스텀 패턴 (정책 중 {@code isCustomPattern = true}인 것)
     * @throws IllegalArgumentException 패턴이 {@link #validatePattern} 규칙에 맞지 않을 때
     */
    public PathNormalizer(Collection<CustomPattern> customPatterns) {
        Map<String, List<Compiled>> byShape = new HashMap<>();
        for (CustomPattern custom : customPatterns) {
            Compiled compiled = Compiled.of(custom);
            byShape.computeIfAbsent(shapeKey(custom.method(), compiled.segments().length), k -> new ArrayList<>())
                    .add(compiled);
        }
        byShape.replaceAll((key, candidates) -> candidates.stream().sorted(PRIORITY).toList());
        this.customByShape = Map.copyOf(byShape);
    }

    /** 커스텀 패턴 없이 자동 규칙만 쓰는 인스턴스. */
    public static PathNormalizer autoOnly() {
        return AUTO_ONLY;
    }

    /**
     * @param method HTTP 메서드. 커스텀 패턴의 메서드와 대소문자까지 같아야 그 패턴을 쓴다
     * @param path   {@code /}로 시작하는 경로. 쿼리가 붙어 있어도 된다 (요청 로그의 path 또는 리소스 키)
     * @return 메서드를 뺀 경로 패턴 (예: {@code /users/:id})
     * @throws IllegalArgumentException 경로가 {@code /}로 시작하지 않을 때
     */
    public String normalize(String method, String path) {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(path, "path");
        String resource = RequestKeys.resourceKey(path);
        if (!resource.startsWith("/")) {
            throw new IllegalArgumentException("경로는 /로 시작해야 합니다: " + path);
        }
        String[] segments = split(resource);

        List<Compiled> candidates = customByShape.get(shapeKey(method, segments.length));
        if (candidates != null) {
            for (Compiled candidate : candidates) {
                if (candidate.matches(segments)) {
                    return candidate.pattern();
                }
            }
        }
        return autoPattern(segments);
    }

    /**
     * 정책 패턴 형식을 검사한다. 정책 API(B8)가 저장 전에 같은 규칙으로 검사한다.
     * <ul>
     *   <li>{@code /}로 시작하고 {@value #MAX_PATTERN_LENGTH}자 이하</li>
     *   <li>공백·제어 문자, 쿼리({@code ?}), 프래그먼트({@code #}) 없음</li>
     *   <li>빈 구간({@code //}) 없음. 끝 슬래시 하나는 허용 ({@code /posts/:slug/})</li>
     *   <li>{@code :}로 시작하는 구간은 변수이고 {@code :이름} 형식. 이름은 영문자나 {@code _}로 시작하고 영문자·숫자·{@code _}만.
     *       변수는 구간 전체를 차지한다 ({@code /files/:name.json} 불가)</li>
     *   <li>그 밖의 구간은 고정 문자열이다. 대소문자를 구분하고, 퍼센트 인코딩도 글자 그대로 비교한다</li>
     * </ul>
     *
     * @throws IllegalArgumentException 규칙에 어긋날 때. 메시지는 사용자에게 보여 줄 수 있는 문장이다
     */
    public static void validatePattern(String pattern) {
        if (pattern == null || pattern.isEmpty()) {
            throw new IllegalArgumentException("패턴을 입력해야 합니다.");
        }
        if (pattern.length() > MAX_PATTERN_LENGTH) {
            throw new IllegalArgumentException("패턴은 " + MAX_PATTERN_LENGTH + "자 이하여야 합니다.");
        }
        if (!pattern.startsWith("/")) {
            throw new IllegalArgumentException("패턴은 /로 시작해야 합니다.");
        }
        if (pattern.codePoints().anyMatch(c -> Character.isWhitespace(c) || Character.isSpaceChar(c)
                || Character.isISOControl(c))) {
            throw new IllegalArgumentException("패턴에 공백이나 제어 문자를 넣을 수 없습니다.");
        }
        if (pattern.indexOf('?') >= 0 || pattern.indexOf('#') >= 0) {
            throw new IllegalArgumentException("패턴에 쿼리(?)나 프래그먼트(#)를 넣을 수 없습니다.");
        }
        String[] segments = split(pattern);
        for (int i = 0; i < segments.length; i++) {
            String segment = segments[i];
            boolean last = i == segments.length - 1;
            if (segment.isEmpty() && !last) {
                throw new IllegalArgumentException("패턴에 빈 구간(//)을 넣을 수 없습니다.");
            }
            if (segment.startsWith(":") && !isVariableName(segment, 1)) {
                throw new IllegalArgumentException(
                        "변수는 :이름 형식이어야 합니다 (영문자나 _로 시작하고 영문자·숫자·_만 사용): " + segment);
            }
        }
    }

    // ---- 자동 규칙 ----

    static String autoPattern(String[] segments) {
        StringBuilder pattern = new StringBuilder();
        for (String segment : segments) {
            pattern.append('/').append(autoSegment(segment));
        }
        return pattern.toString();
    }

    /** 순서가 중요하다: 숫자만으로 된 16자 이상 값은 hex이기도 하지만 {@code :id}다. */
    static String autoSegment(String segment) {
        if (isDigits(segment)) {
            return ID;
        }
        if (isUuid(segment)) {
            return UUID;
        }
        if (segment.length() >= MIN_HASH_LENGTH && isHex(segment, 0, segment.length())) {
            return HASH;
        }
        return segment;
    }

    private static boolean isDigits(String s) {
        if (s.isEmpty()) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        return true;
    }

    /** 8-4-4-4-12 hex, 대소문자 무관. 버전 비트는 보지 않는다. 하이픈 없는 32자는 {@code :hash}가 된다. */
    private static boolean isUuid(String s) {
        return s.length() == UUID_LENGTH
                && s.charAt(8) == '-' && s.charAt(13) == '-' && s.charAt(18) == '-' && s.charAt(23) == '-'
                && isHex(s, 0, 8) && isHex(s, 9, 13) && isHex(s, 14, 18) && isHex(s, 19, 23) && isHex(s, 24, 36);
    }

    private static boolean isHex(String s, int from, int to) {
        for (int i = from; i < to; i++) {
            char c = s.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    // ---- 커스텀 패턴 ----

    /** {@code "/"} → [""], {@code "/a/b/"} → ["a", "b", ""]. 빈 구간도 하나의 구간으로 센다. */
    static String[] split(String path) {
        return path.substring(1).split("/", -1);
    }

    private static boolean isVariableName(String segment, int from) {
        if (segment.length() <= from) {
            return false;
        }
        char first = segment.charAt(from);
        if (!(isAsciiLetter(first) || first == '_')) {
            return false;
        }
        for (int i = from + 1; i < segment.length(); i++) {
            char c = segment.charAt(i);
            if (!(isAsciiLetter(c) || (c >= '0' && c <= '9') || c == '_')) {
                return false;
            }
        }
        return true;
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z');
    }

    private static String shapeKey(String method, int segmentCount) {
        return method + " " + segmentCount;
    }

    private static int compareLiteralFirst(Compiled a, Compiled b) {
        for (int i = 0; i < a.segments().length; i++) {
            boolean aVariable = a.segments()[i] == null;
            boolean bVariable = b.segments()[i] == null;
            if (aVariable != bVariable) {
                return aVariable ? 1 : -1;
            }
        }
        return 0;
    }

    /** 사용자가 등록한 커스텀 패턴. 메서드와 경로 패턴({@code /posts/:slug})의 쌍이다. */
    public record CustomPattern(String method, String pattern) {

        public CustomPattern {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(pattern, "pattern");
        }
    }

    /**
     * 검사를 마친 커스텀 패턴. {@code segments[i]}가 {@code null}이면 변수 구간이다.
     * 변수는 비어 있지 않은 구간 하나와 맞고, 고정 구간은 글자가 정확히 같아야 맞는다.
     */
    record Compiled(String pattern, String[] segments, int variableCount) {

        static Compiled of(CustomPattern custom) {
            validatePattern(custom.pattern());
            String[] segments = split(custom.pattern());
            int variables = 0;
            for (int i = 0; i < segments.length; i++) {
                if (segments[i].startsWith(":")) {
                    segments[i] = null;
                    variables++;
                }
            }
            return new Compiled(custom.pattern(), segments, variables);
        }

        boolean matches(String[] path) {
            for (int i = 0; i < segments.length; i++) {
                String literal = segments[i];
                if (literal == null ? path[i].isEmpty() : !literal.equals(path[i])) {
                    return false;
                }
            }
            return true;
        }
    }
}
