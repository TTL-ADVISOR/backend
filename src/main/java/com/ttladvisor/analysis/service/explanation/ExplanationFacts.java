package com.ttladvisor.analysis.service.explanation;

import com.ttladvisor.analysis.domain.entity.EndpointResult;
import com.ttladvisor.analysis.domain.entity.TtlSimPoint;
import com.ttladvisor.analysis.domain.enums.Verdict;
import com.ttladvisor.analysis.service.AnalysisParams;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * AI에 보내는 집계 값과, AI가 쓴 글의 숫자 검사.
 * 원본 로그(전체 경로, 쿼리, 시각)는 넣지 않는다. 숫자는 화면에 쓰는 단위로 바꿔 보내 AI가 계산할 일을 없앤다.
 */
public final class ExplanationFacts {

    /** 숫자와 바로 뒤의 단위. v1처럼 영문에 붙은 숫자는 이름의 일부로 보고 건너뛴다 */
    private static final Pattern NUMBER = Pattern.compile(
            "(?<![A-Za-z0-9_.,])(\\d[\\d,]*(?:\\.\\d+)?)\\s*(%|퍼센트|ms|밀리초|초|분|시간|일|건|회|번|개|MB|KB|GB)?");

    /** "10분 40초"처럼 이어 쓴 시간. 통째로 초로 바꿔 비교해야 "10분"만 쓴 글을 맞다고 하지 않는다 */
    private static final Pattern DURATION = Pattern.compile("(?<![A-Za-z0-9_.,])(?=\\d)"
            + "(?:([\\d,]+)\\s*일\\s*)?(?:([\\d,]+)\\s*시간\\s*)?(?:([\\d,]+)\\s*분\\s*)?(?:([\\d,]+)\\s*초)?");
    private static final int[] DURATION_UNITS = {86400, 3600, 60, 1};

    private final String text;
    private final String pattern;
    private final Set<String> numbers;

    private ExplanationFacts(String text, String pattern) {
        this.text = text;
        this.pattern = pattern;
        this.numbers = numbersIn(text.replace(pattern, " "));
    }

    public static ExplanationFacts of(EndpointResult r, List<TtlSimPoint> points, AnalysisParams params) {
        StringBuilder out = new StringBuilder();
        line(out, "엔드포인트", r.getMethod() + " " + r.getPattern());
        line(out, "판정", switch (r.getVerdict()) {
            case CACHE -> "캐시 추천";
            case DONT_CACHE -> "캐시 비추천";
            case INSUFFICIENT_DATA -> "데이터 부족";
        });
        if (r.getVerdict() == Verdict.CACHE && r.getRecommendedTtlSec() != null) {
            line(out, "추천 TTL", seconds(r.getRecommendedTtlSec()));
        }
        line(out, "규칙이 정한 근거", r.getReason());
        line(out, "요청 수", r.getRequestCount() + "건");
        line(out, "서로 다른 캐시 키", r.getUniqueKeys() + "개");
        line(out, "쓰기 비율", percent(r.getWriteRatio()));
        if (r.getAvgLatencyMs() != null) {
            line(out, "평균 응답 시간", decimal(r.getAvgLatencyMs()) + "ms");
        }
        if (r.getMedianChangeIntervalSec() != null) {
            line(out, "데이터 변경 주기(중앙값)", seconds(r.getMedianChangeIntervalSec()));
        }
        line(out, "허용한 지연", r.getMaxStalenessSec() == null ? "제한 없음" : seconds(r.getMaxStalenessSec()));
        line(out, "오래된 응답 허용 기준", percent(params.maxStaleRate()) + " 이하");
        line(out, "추천 규칙", "기준을 지키는 후보 중 최대 히트율의 " + percent(params.kneeRatio())
                + "에 처음 도달하는 가장 짧은 TTL");
        line(out, "판정에 필요한 최소 요청 수", params.minRequestCount() + "건");
        line(out, "캐시할 만한 최소 히트율", percent(params.minHitRate()));
        if (!points.isEmpty()) {
            out.append("TTL별 시뮬레이션:\n");
            for (TtlSimPoint p : points) {
                out.append("  - ").append(seconds(p.getTtlSec()))
                        .append(": 히트율 ").append(percent(p.getHitRate()))
                        .append(", 오래된 응답 ").append(percent(p.getStaleRate())).append('\n');
            }
        }
        return new ExplanationFacts(out.toString(), r.getPattern());
    }

    public String text() {
        return text;
    }

    /**
     * 글에 나온 숫자가 모두 보낸 값에 있는지. 단위까지 같아야 한다 (5분을 5초로 쓰면 거절).
     * 값의 이름을 바꿔 쓴 경우(히트율을 쓰기 비율이라고 한 경우)까지는 잡지 못한다.
     */
    public boolean supports(String written) {
        return numbers.containsAll(numbersIn(written.replace(pattern, " ")));
    }

    private static Set<String> numbersIn(String text) {
        Set<String> found = new HashSet<>();
        String rest = DURATION.matcher(text).replaceAll(match -> {
            if (match.group().isEmpty()) {
                return "";
            }
            BigDecimal total = BigDecimal.ZERO;
            for (int i = 0; i < DURATION_UNITS.length; i++) {
                String part = match.group(i + 1);
                if (part != null) {
                    total = total.add(new BigDecimal(part.replace(",", "")).multiply(BigDecimal.valueOf(DURATION_UNITS[i])));
                }
            }
            found.add(total.stripTrailingZeros().toPlainString() + "초");
            return " ";
        });
        Matcher m = NUMBER.matcher(rest);
        while (m.find()) {
            String number = new BigDecimal(m.group(1).replace(",", "")).stripTrailingZeros().toPlainString();
            found.add(number + unit(m.group(2)));
        }
        return found;
    }

    private static String unit(String unit) {
        return switch (unit == null ? "" : unit) {
            case "퍼센트" -> "%";
            case "밀리초" -> "ms";
            case "회", "번" -> "건";
            case String other -> other;
        };
    }

    private static void line(StringBuilder out, String name, String value) {
        out.append(name).append(": ").append(value).append('\n');
    }

    private static String percent(double ratio) {
        return decimal(ratio * 100) + "%";
    }

    private static String decimal(double value) {
        return BigDecimal.valueOf(value).setScale(1, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }

    /** 화면과 같은 단위와 초를 함께 적는다: 300초 → "5분(300초)", 389초 → "6분 29초(389초)" */
    private static String seconds(int sec) {
        if (sec < 60) {
            return sec + "초";
        }
        StringBuilder out = new StringBuilder();
        int rest = sec;
        for (var unit : List.of(Map.entry(86400, "일"), Map.entry(3600, "시간"), Map.entry(60, "분"), Map.entry(1, "초"))) {
            int count = rest / unit.getKey();
            if (count > 0) {
                out.append(out.isEmpty() ? "" : " ").append(count).append(unit.getValue());
                rest -= count * unit.getKey();
            }
        }
        return out + "(" + sec + "초)";
    }
}
