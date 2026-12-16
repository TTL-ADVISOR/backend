package com.ttladvisor.analysis.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ttladvisor.analysis.domain.enums.Verdict;
import com.ttladvisor.upload.service.PathNormalizer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class LogAnalyzerTest {

    private static AnalysisParams params(List<Integer> ttls, List<AnalysisParams.Policy> policies) {
        return new AnalysisParams(ttls, List.of(), null, 0.01, 0.9, 1, 0.1, true, policies);
    }

    private static LogAnalyzer.Entry entry(long sec, String method, String path, int status, Integer latency,
                                           String hash) {
        return new LogAnalyzer.Entry(sec * 1000, method, path, method + " " + path, status, latency, 100, hash);
    }

    private static LogAnalyzer analyzer(AnalysisParams params) {
        return new LogAnalyzer(params, PathNormalizer.autoOnly(), 10);
    }

    @Test
    void GET_2xx만_읽기이고_성공한_쓰기만_쓰기로_센다() {
        var analyzer = analyzer(params(List.of(60), List.of()));
        analyzer.accept(entry(0, "GET", "/users/1", 200, 10, null));
        analyzer.accept(entry(1, "GET", "/users/1", 404, 10, null));     // 읽기 아님
        analyzer.accept(entry(2, "HEAD", "/users/1", 200, 10, null));    // 읽기 아님
        analyzer.accept(entry(3, "PUT", "/users/1", 500, 10, null));     // 실패한 쓰기: 무효화 안 함
        analyzer.accept(entry(4, "GET", "/users/1", 200, 30, null));     // hit
        analyzer.accept(entry(5, "PATCH", "/users/1", 204, 10, null));   // 쓰기: 무효화
        analyzer.accept(entry(6, "GET", "/users/1", 200, 20, null));     // miss
        analyzer.accept(entry(7, "GET", "/users/2", 200, null, null));

        var result = analyzer.finish().getFirst();

        assertThat(result.pattern()).isEqualTo("/users/:id");
        assertThat(result.requestCount()).isEqualTo(4);
        assertThat(result.uniqueKeys()).isEqualTo(2);
        assertThat(result.writeRatio()).isEqualTo(1.0 / 5);
        assertThat(result.avgLatencyMs()).isEqualTo(20.0);
        assertThat(result.points().getFirst().hits()).isEqualTo(1);
    }

    @Test
    void 결과는_요청_수가_많은_순이고_읽기가_없는_패턴은_빠진다() {
        var analyzer = analyzer(params(List.of(60), List.of()));
        analyzer.accept(entry(0, "GET", "/b", 200, null, null));
        analyzer.accept(entry(1, "GET", "/a", 200, null, null));
        analyzer.accept(entry(2, "GET", "/a", 200, null, null));
        analyzer.accept(entry(3, "POST", "/only-write", 201, null, null));

        assertThat(analyzer.finish()).extracting(LogAnalyzer.EndpointAnalysis::pattern).containsExactly("/a", "/b");
    }

    @Test
    void 정책의_허용_staleness를_그_패턴에만_적용한다() {
        var policy = new AnalysisParams.Policy("GET", "/a", 10, false);
        var analyzer = analyzer(new AnalysisParams(List.of(5, 60), List.of(), 30, 0.01, 0.9, 1, 0.1, true,
                List.of(policy)));
        analyzer.accept(entry(0, "GET", "/a", 200, null, null));
        analyzer.accept(entry(1, "GET", "/b", 200, null, null));

        assertThat(analyzer.finish()).extracting(LogAnalyzer.EndpointAnalysis::maxStalenessSec).containsExactly(10, 30);
    }

    @Test
    void 해시가_있으면_해시_변화로_변경_주기를_잰다() {
        var analyzer = analyzer(params(List.of(60), List.of()));
        analyzer.accept(entry(0, "GET", "/a", 200, null, "v1"));
        analyzer.accept(entry(10, "GET", "/a", 200, null, "v2"));
        analyzer.accept(entry(11, "PUT", "/a", 200, null, null));
        analyzer.accept(entry(30, "GET", "/a", 200, null, "v3"));
        analyzer.accept(entry(70, "GET", "/a", 200, null, "v4"));

        // 변경 시각 10, 30, 70 → 간격 20, 40 → 중앙값 30초
        assertThat(analyzer.finish().getFirst().medianChangeIntervalSec()).isEqualTo(30);
    }

    @Test
    void 해시가_없으면_쓰기_간격으로_변경_주기를_재고_변경이_하나뿐이면_null이다() {
        var analyzer = analyzer(params(List.of(60), List.of()));
        analyzer.accept(entry(0, "GET", "/a", 200, null, null));
        analyzer.accept(entry(5, "PUT", "/a", 200, null, null));
        analyzer.accept(entry(25, "PUT", "/a", 200, null, null));
        analyzer.accept(entry(26, "GET", "/b", 200, null, null));
        analyzer.accept(entry(27, "PUT", "/b", 200, null, null));

        var results = analyzer.finish();
        assertThat(results).filteredOn(r -> r.pattern().equals("/a")).singleElement()
                .extracting(LogAnalyzer.EndpointAnalysis::medianChangeIntervalSec).isEqualTo(20);
        assertThat(results).filteredOn(r -> r.pattern().equals("/b")).singleElement()
                .extracting(LogAnalyzer.EndpointAnalysis::medianChangeIntervalSec).isNull();
    }

    @Test
    void 평가할_TTL이_없으면_데이터_부족이고_지점이_없다() {
        var analyzer = analyzer(new AnalysisParams(List.of(), List.of(60), null, 0.01, 0.9, 1, 0.1, true, List.of()));
        analyzer.accept(entry(0, "GET", "/a", 200, null, null));

        var result = analyzer.finish().getFirst();
        assertThat(result.points()).isEmpty();
        assertThat(result.recommendation().verdict()).isEqualTo(Verdict.INSUFFICIENT_DATA);
    }

    @Test
    void 패턴이_한도를_넘으면_멈춘다() {
        var analyzer = new LogAnalyzer(params(List.of(60), List.of()), PathNormalizer.autoOnly(), 2);
        analyzer.accept(entry(0, "GET", "/a", 200, null, null));
        analyzer.accept(entry(1, "GET", "/b", 200, null, null));

        assertThatThrownBy(() -> analyzer.accept(entry(2, "GET", "/c", 200, null, null)))
                .isInstanceOf(LogAnalyzer.TooManyPatternsException.class);
    }

    @Test
    void 컬럼보다_긴_패턴은_자른다() {
        var analyzer = analyzer(params(List.of(60), List.of()));
        analyzer.accept(entry(0, "GET", "/" + "x".repeat(400), 200, null, null));

        assertThat(analyzer.finish().getFirst().pattern()).hasSize(255);
    }

    @Test
    void 로그_기간의_절반을_넘는_TTL은_뺀다() {
        var split = AnalysisParams.splitByDuration(List.of(10, 30, 60), Duration.ofSeconds(60));

        assertThat(split.included()).containsExactly(10, 30);
        assertThat(split.excluded()).containsExactly(60);
    }
}
