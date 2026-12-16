package com.ttladvisor.analysis.service;

import com.ttladvisor.analysis.domain.entity.EndpointResult;
import com.ttladvisor.analysis.domain.enums.Verdict;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/**
 * 분석 결과를 추천 설정 글로 만든다 (API 4-5). 키는 {@code "GET /products/:id"}, 값은 추천 TTL(초)이다.
 *
 * <p>{@code includeAll}이면 캐시하지 않는 엔드포인트도 사유와 함께 남긴다.
 * YAML은 값 없이 주석으로, JSON은 값 {@code null}과 {@code _reasons} 객체로 남긴다.
 */
@Component
public class ConfigExporter {

    private final ObjectMapper objectMapper;

    public ConfigExporter(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public String yaml(long analysisId, long uploadId, List<EndpointResult> results, boolean includeAll) {
        StringBuilder text = new StringBuilder()
                .append("# TTL Advisor analysis #").append(analysisId)
                .append(" (upload #").append(uploadId).append(")\n")
                .append("cache:\n");
        boolean anyCached = results.stream().anyMatch(r -> r.getVerdict() == Verdict.CACHE);
        text.append(anyCached ? "  ttl:\n" : "  ttl: {}\n");
        for (EndpointResult r : results) {
            if (r.getVerdict() == Verdict.CACHE) {
                // JSON 문자열은 YAML의 큰따옴표 문자열로도 올바르다
                text.append("    ").append(quoted(name(r))).append(": ").append(r.getRecommendedTtlSec()).append('\n');
            }
        }
        if (includeAll) {
            for (EndpointResult r : results) {
                if (r.getVerdict() != Verdict.CACHE) {
                    text.append("    # ").append(quoted(name(r))).append(": ").append(reason(r)).append('\n');
                }
            }
        }
        return text.toString();
    }

    public String json(List<EndpointResult> results, boolean includeAll) {
        Map<String, Integer> ttl = new LinkedHashMap<>();
        Map<String, String> reasons = new LinkedHashMap<>();
        for (EndpointResult r : results) {
            if (r.getVerdict() == Verdict.CACHE) {
                ttl.put(name(r), r.getRecommendedTtlSec());
            }
        }
        if (includeAll) {
            for (EndpointResult r : results) {
                if (r.getVerdict() != Verdict.CACHE) {
                    ttl.put(name(r), null);
                    reasons.put(name(r), reason(r));
                }
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("cache", Map.of("ttl", ttl));
        if (includeAll) {
            root.put("_reasons", reasons);
        }
        return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(root) + "\n";
    }

    private String quoted(String value) {
        return objectMapper.writeValueAsString(value);
    }

    private static String name(EndpointResult r) {
        return r.getMethod() + " " + r.getPattern();
    }

    /** 예: {@code DONT_CACHE (최대 히트율 8%, 쓰기 비율 35%)}, {@code INSUFFICIENT_DATA (요청 120건)} */
    private static String reason(EndpointResult r) {
        String detail;
        if (r.getVerdict() == Verdict.INSUFFICIENT_DATA) {
            detail = "요청 " + r.getRequestCount() + "건";
        } else if (r.getExpectedHitRate() != null) {
            detail = "최대 히트율 " + TtlRecommender.percent(r.getExpectedHitRate())
                    + ", 쓰기 비율 " + TtlRecommender.percent(r.getWriteRatio());
        } else {
            // 허용 staleness나 stale 비율 때문에 후보가 없었던 경우: 저장한 근거를 그대로 쓴다
            detail = r.getReason();
        }
        return r.getVerdict() + " (" + detail + ")";
    }
}
