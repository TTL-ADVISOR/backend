package com.ttladvisor.analysis.service.explanation;

import static org.assertj.core.api.Assertions.assertThat;

import com.ttladvisor.analysis.domain.entity.EndpointResult;
import com.ttladvisor.analysis.domain.enums.Verdict;
import com.ttladvisor.analysis.service.AnalysisParams;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ExplanationFactsTest {

    private static final AnalysisParams PARAMS = new AnalysisParams(List.of(300), List.of(), null, 0.01, 0.9, 100,
            0.1, true, List.of());

    private final ExplanationFacts facts = ExplanationFacts.of(new EndpointResult(null, "GET", "/v1/shops/2024/:id",
            2400, 31, 0.043, 48.25, 640, null, 300, 0.912, Verdict.CACHE, "최대 히트율의 90%에 도달"), List.of(), PARAMS);

    @Test
    void 화면_단위로_바꿔_보낸다() {
        assertThat(facts.text()).contains("추천 TTL: 5분(300초)", "요청 수: 2400건", "쓰기 비율: 4.3%",
                "평균 응답 시간: 48.3ms", "데이터 변경 주기(중앙값): 10분 40초(640초)", "허용한 지연: 제한 없음");
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "TTL을 5분으로 두면 좋아요.",
        "요청 2,400번 중 쓰기는 4.3퍼센트예요.",
        "GET /v1/shops/2024/:id 는 300초가 알맞아요.",
        "데이터는 10분 40초마다 바뀌어요.",
        "숫자 없이 쓴 글이에요."
    })
    void 보낸_숫자만_쓴_글은_통과한다(String written) {
        assertThat(facts.supports(written)).isTrue();
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "TTL을 10분으로 두세요.",
        "TTL을 5초로 두세요.",
        "TTL을 1.5시간으로 두세요.",
        "데이터는 40초마다 바뀌어요.",
        "최대5시간까지 괜찮아요.",
        "히트율이 95%예요.",
        "2024건을 봤어요."
    })
    void 없는_숫자나_다른_단위는_거절한다(String written) {
        assertThat(facts.supports(written)).isFalse();
    }
}
