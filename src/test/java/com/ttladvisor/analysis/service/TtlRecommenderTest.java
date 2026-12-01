package com.ttladvisor.analysis.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ttladvisor.analysis.domain.enums.Verdict;
import com.ttladvisor.analysis.service.TtlRecommender.Candidate;
import com.ttladvisor.analysis.service.TtlRecommender.Params;
import com.ttladvisor.analysis.service.TtlRecommender.Recommendation;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class TtlRecommenderTest {

    /** 소개 화면 예시와 같은 후보 (1초 ~ 1시간) */
    private static final int[] TTLS = {1, 5, 10, 30, 60, 120, 300, 600, 1800, 3600};

    private final TtlRecommender recommender = new TtlRecommender(Params.DEFAULTS);

    /** 퍼센트 값으로 후보를 만든다 (소개 화면 예시 `frontend/src/features/landing/examples.ts`와 같은 숫자) */
    private static List<Candidate> curve(double[] hitPercent, double[] stalePercent) {
        List<Candidate> candidates = new ArrayList<>();
        for (int i = 0; i < TTLS.length; i++) {
            candidates.add(new Candidate(TTLS[i], hitPercent[i] / 100, stalePercent[i] / 100));
        }
        return candidates;
    }

    private static final double[] NO_STALE = new double[10];

    private Recommendation recommend(List<Candidate> candidates) {
        return recommender.recommend(1_000, 0.02, null, candidates, List.of());
    }

    @Test
    void 상품_상세_예시는_1분을_추천한다() {
        var candidates = curve(new double[] {4, 15, 27, 55, 74, 77, 79, 80, 81, 81},
                new double[] {0, 0, 0, 0.1, 0.3, 0.6, 1.4, 2.8, 5.1, 7.9});

        Recommendation result = recommend(candidates);

        // stale 1% 이하는 2분까지, 그 안의 최대 히트율 77%의 90%(69.3%)에 처음 닿는 것이 1분(74%)
        assertThat(result.verdict()).isEqualTo(Verdict.CACHE);
        assertThat(result.ttlSec()).isEqualTo(60);
        assertThat(result.expectedHitRate()).isEqualTo(0.74);
        assertThat(result.reason()).isEqualTo("TTL 60초에서 최대 히트율 77%의 90%에 도달 (예상 히트율 74%, stale 0.3%)");
    }

    @Test
    void 소개_화면의_나머지_예시도_같은_판정을_낸다() {
        // 상품 목록: 1분부터 stale 1% 초과 → 30초
        assertThat(recommend(curve(new double[] {5, 22, 38, 68, 71, 73, 74, 74, 74, 74},
                new double[] {0, 0.1, 0.2, 0.6, 1.2, 2.3, 4.8, 7.5, 11, 14})).ttlSec()).isEqualTo(30);
        // 카테고리: 오래된 응답 없음, 10분이 최대 99%의 90%를 처음 넘는다
        assertThat(recommend(curve(new double[] {8, 25, 38, 58, 70, 79, 88, 96, 98, 99}, NO_STALE)).ttlSec())
                .isEqualTo(600);
        // 배너: 요청이 드물어 1시간
        assertThat(recommend(curve(new double[] {1, 4, 8, 18, 30, 45, 62, 74, 88, 99}, NO_STALE)).ttlSec())
                .isEqualTo(3600);
        // 장바구니·주문: 히트율 10% 미만
        assertThat(recommend(curve(new double[] {0, 0, 1, 2, 3, 4, 5, 6, 6, 6},
                new double[] {0, 0.4, 0.9, 2.1, 3.5, 5.2, 8, 11, 15, 18})).verdict()).isEqualTo(Verdict.DONT_CACHE);
        assertThat(recommend(curve(new double[] {0, 0, 0, 1, 1, 2, 2, 3, 3, 3},
                new double[] {0, 0, 0, 0.2, 0.4, 0.6, 0.9, 1.3, 2, 2.6})).verdict()).isEqualTo(Verdict.DONT_CACHE);
    }

    @Test
    void 허용_staleness보다_긴_TTL은_후보에서_뺀다() {
        var candidates = curve(new double[] {4, 15, 27, 55, 74, 77, 79, 80, 81, 81}, NO_STALE);

        Recommendation result = recommender.recommend(1_000, 0, 30, candidates, List.of());

        // 30초 이하만 남고 그 안의 최대 55%의 90%(49.5%)에 닿는 것이 30초
        assertThat(result.ttlSec()).isEqualTo(30);
    }

    @Test
    void 허용_staleness_안에_후보가_없으면_캐시_비추천이다() {
        var candidates = List.of(new Candidate(5, 0.5, 0), new Candidate(10, 0.6, 0));

        Recommendation result = recommender.recommend(1_000, 0, 2, candidates, List.of());

        assertThat(result.verdict()).isEqualTo(Verdict.DONT_CACHE);
        assertThat(result.ttlSec()).isNull();
        assertThat(result.expectedHitRate()).isNull();
        assertThat(result.reason()).isEqualTo("허용 staleness 2초 이하인 TTL 후보가 없음");
    }

    @Test
    void 모든_후보의_stale_비율이_기준을_넘으면_캐시_비추천이다() {
        var candidates = List.of(new Candidate(1, 0.3, 0.02), new Candidate(5, 0.6, 0.05));

        Recommendation result = recommend(candidates);

        assertThat(result.verdict()).isEqualTo(Verdict.DONT_CACHE);
        assertThat(result.reason()).isEqualTo("모든 TTL 후보에서 stale 비율이 1%를 넘음 (가장 낮은 값 2%)");
    }

    @Test
    void 최대_히트율이_기준보다_낮으면_캐시_비추천이고_쓰기_비율을_근거에_남긴다() {
        var candidates = List.of(new Candidate(1, 0.02, 0), new Candidate(60, 0.08, 0));

        Recommendation result = recommender.recommend(1_000, 0.35, null, candidates, List.of());

        assertThat(result.verdict()).isEqualTo(Verdict.DONT_CACHE);
        assertThat(result.expectedHitRate()).isEqualTo(0.08);
        assertThat(result.reason()).isEqualTo("최대 히트율 8%로 기준 10% 미만, 쓰기 비율 35%");
    }

    @Test
    void 최대_히트율이_기준과_같으면_캐시한다() {
        var candidates = List.of(new Candidate(1, 0.05, 0), new Candidate(60, 0.1, 0));

        assertThat(recommend(candidates).verdict()).isEqualTo(Verdict.CACHE);
    }

    @Test
    void 최대_히트율은_걸러진_후보_안에서_잰다() {
        // 3600초는 히트율이 높지만 stale이 커서 빠진다. 남은 후보의 최대 0.5 기준이면 60초(0.45)가 90%에 닿는다
        var candidates = List.of(
                new Candidate(10, 0.3, 0),
                new Candidate(60, 0.45, 0.005),
                new Candidate(300, 0.5, 0.01),
                new Candidate(3600, 0.95, 0.2));

        Recommendation result = recommend(candidates);

        assertThat(result.ttlSec()).isEqualTo(60);
        assertThat(result.reason()).startsWith("TTL 60초에서 최대 히트율 50%의 90%에 도달");
    }

    @Test
    void 무릎_지점과_정확히_같은_히트율도_닿은_것으로_본다() {
        // 0.9 × 0.9 = 0.81은 부동소수로 0.81보다 조금 크다
        var candidates = List.of(new Candidate(10, 0.81, 0), new Candidate(60, 0.9, 0));

        assertThat(recommend(candidates).ttlSec()).isEqualTo(10);
    }

    @ParameterizedTest
    @CsvSource({"99, INSUFFICIENT_DATA", "100, CACHE"})
    void 요청이_기준보다_적으면_데이터_부족이다(long requestCount, Verdict expected) {
        var candidates = List.of(new Candidate(60, 0.5, 0));

        Recommendation result = recommender.recommend(requestCount, 0, null, candidates, List.of());

        assertThat(result.verdict()).isEqualTo(expected);
        if (expected == Verdict.INSUFFICIENT_DATA) {
            assertThat(result.reason()).isEqualTo("요청 99건으로 기준 100건보다 적음");
            assertThat(result.ttlSec()).isNull();
            assertThat(result.expectedHitRate()).isNull();
        }
    }

    @Test
    void 평가할_후보가_없으면_데이터_부족이다() {
        Recommendation result = recommender.recommend(1_000, 0, null, List.of(), List.of(1800, 3600));

        assertThat(result.verdict()).isEqualTo(Verdict.INSUFFICIENT_DATA);
        assertThat(result.reason()).isEqualTo("로그 기간이 짧아 평가할 TTL 후보가 없음 (제외: 1800초, 3600초)");
    }

    @Test
    void 로그_기간_때문에_뺀_후보는_근거_끝에_남긴다() {
        var candidates = List.of(new Candidate(60, 0.5, 0));

        Recommendation result = recommender.recommend(1_000, 0, null, candidates, List.of(21600, 86400));

        assertThat(result.reason()).isEqualTo(
                "TTL 60초에서 최대 히트율 50%의 90%에 도달 (예상 히트율 50%, stale 0%) · 로그 기간이 짧아 21600초, 86400초 후보 제외");
    }

    @Test
    void 파라미터를_바꾸면_추천도_바뀐다() {
        var candidates = List.of(
                new Candidate(10, 0.4, 0),
                new Candidate(60, 0.7, 0.03),
                new Candidate(300, 0.8, 0.04));

        // 기본값(stale 1%)이면 10초만 남는다
        assertThat(recommend(candidates).ttlSec()).isEqualTo(10);
        // stale 5%까지 받고 무릎을 최대의 80%로 낮추면 60초(0.7 ≥ 0.64)
        var loose = new TtlRecommender(new Params(0.05, 0.8, 100, 0.1));
        assertThat(loose.recommend(1_000, 0, null, candidates, List.of()).ttlSec()).isEqualTo(60);
    }

    @Test
    void 시뮬레이터_결과로_후보를_만든다() {
        var point = new TtlSimulator.Point(60, 200, 150, 2, 0, 0, 0);

        assertThat(Candidate.from(point)).isEqualTo(new Candidate(60, 0.75, 0.01));
    }

    @Test
    void 퍼센트는_소수_둘째_자리까지_쓰고_뒤의_0은_뺀다() {
        assertThat(TtlRecommender.percent(0.93)).isEqualTo("93%");
        assertThat(TtlRecommender.percent(0.004)).isEqualTo("0.4%");
        assertThat(TtlRecommender.percent(0.0004)).isEqualTo("0.04%");
        assertThat(TtlRecommender.percent(0.12345)).isEqualTo("12.35%");
        assertThat(TtlRecommender.percent(0)).isEqualTo("0%");
    }

    @Test
    void 후보가_오름차순이_아니거나_파라미터가_범위를_벗어나면_받지_않는다() {
        var unordered = List.of(new Candidate(60, 0.5, 0), new Candidate(10, 0.4, 0));
        assertThatThrownBy(() -> recommend(unordered)).isInstanceOf(IllegalArgumentException.class);

        assertThatThrownBy(() -> new Params(1.5, 0.9, 100, 0.1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Params(0.01, 0, 100, 0.1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Params(0.01, 0.9, -1, 0.1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Params(0.01, 0.9, 100, 2)).isInstanceOf(IllegalArgumentException.class);
    }
}
