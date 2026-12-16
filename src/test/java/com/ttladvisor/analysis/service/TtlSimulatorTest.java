package com.ttladvisor.analysis.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.groups.Tuple.tuple;

import com.ttladvisor.analysis.service.TtlSimulator.Point;
import com.ttladvisor.analysis.service.TtlSimulator.Read;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

class TtlSimulatorTest {

    private static final long SEC = 1000;

    /** 쿼리 없는 경로로 만든 읽기: 캐시 키 "GET 경로", 리소스 키 "경로" */
    private static Read get(long tsMillis, String path) {
        return new Read(tsMillis, "GET " + path, path, null, null, null);
    }

    private static Read get(long tsMillis, String path, Integer latencyMs, Integer sizeBytes, String respHash) {
        return new Read(tsMillis, "GET " + path, path, latencyMs, sizeBytes, respHash);
    }

    private static Point only(TtlSimulator simulator) {
        assertThat(simulator.results()).hasSize(1);
        return simulator.results().getFirst();
    }

    @Test
    void 첫_요청은_miss이고_만료_전에_다시_오면_hit이다() {
        var simulator = new TtlSimulator(List.of(10), true);
        simulator.read(get(0, "/products/1"));          // miss, 10초에 만료
        simulator.read(get(5 * SEC, "/products/1"));    // hit
        simulator.read(get(10 * SEC, "/products/1"));   // 만료 시각과 같으면 이미 만료 → miss, 20초에 만료
        simulator.read(get(15 * SEC, "/products/1"));   // hit
        simulator.read(get(25 * SEC, "/products/1"));   // miss

        Point point = only(simulator);
        assertThat(point.requests()).isEqualTo(5);
        assertThat(point.hits()).isEqualTo(2);
        assertThat(point.hitRate()).isEqualTo(0.4);
    }

    @Test
    void hit은_만료_시각을_늘리지_않는다() {
        var simulator = new TtlSimulator(List.of(10), true);
        simulator.read(get(0, "/a"));         // miss, 10초에 만료
        simulator.read(get(9 * SEC, "/a"));   // hit (만료는 여전히 10초)
        simulator.read(get(10 * SEC, "/a"));  // miss

        assertThat(only(simulator).hits()).isEqualTo(1);
    }

    @Test
    void 캐시_키마다_따로_저장한다() {
        var simulator = new TtlSimulator(List.of(60), true);
        simulator.read(new Read(0, "GET /products/1?lang=ko", "/products/1", null, null, null));
        simulator.read(new Read(SEC, "GET /products/1?lang=en", "/products/1", null, null, null));
        simulator.read(new Read(2 * SEC, "GET /products/1?lang=ko", "/products/1", null, null, null));

        Point point = only(simulator);
        assertThat(point.hits()).isEqualTo(1);
        assertThat(point.peakLiveKeys()).isEqualTo(2);
    }

    @Test
    void 모든_TTL_후보를_한_번에_재생하고_오름차순으로_돌려준다() {
        var simulator = new TtlSimulator(List.of(1, 5, 30), true);
        for (long t = 0; t <= 20; t += 2) {
            simulator.read(get(t * SEC, "/categories"));
        }

        // 2초 간격 요청 11개. 1초는 늘 만료, 5초는 miss 뒤 두 번 hit, 30초는 첫 요청만 miss
        assertThat(simulator.results())
                .extracting(Point::ttlSec, Point::hits)
                .containsExactly(tuple(1, 0L), tuple(5, 7L), tuple(30, 10L));
    }

    @Test
    void 같은_리소스에_쓰기가_오면_그_리소스의_캐시를_모두_지운다() {
        var simulator = new TtlSimulator(List.of(60), true);
        simulator.read(new Read(0, "GET /products/1?lang=ko", "/products/1", null, null, null));
        simulator.read(new Read(0, "GET /products/1?lang=en", "/products/1", null, null, null));
        simulator.read(get(0, "/products/2"));
        simulator.write(SEC, "/products/1");
        simulator.read(new Read(2 * SEC, "GET /products/1?lang=ko", "/products/1", null, null, null)); // miss
        simulator.read(new Read(2 * SEC, "GET /products/1?lang=en", "/products/1", null, null, null)); // miss
        simulator.read(get(2 * SEC, "/products/2"));                                                     // hit
        simulator.read(new Read(3 * SEC, "GET /products/1?lang=ko", "/products/1", null, null, null)); // 다시 hit

        assertThat(only(simulator).hits()).isEqualTo(2);
    }

    @Test
    void 쓰기는_리소스_키가_정확히_같을_때만_지운다() {
        var simulator = new TtlSimulator(List.of(60), true);
        simulator.read(get(0, "/products"));
        simulator.read(get(0, "/products/1"));
        simulator.write(SEC, "/products/1");     // 목록 /products는 지우지 않는다
        simulator.write(SEC, "/products/1/a");   // 하위 경로도 다른 리소스다
        simulator.read(get(2 * SEC, "/products"));
        simulator.read(get(2 * SEC, "/products/1"));

        assertThat(only(simulator).hits()).isEqualTo(1);
    }

    @Test
    void 쓰기_무효화를_끄면_쓰기가_와도_hit이다() {
        var simulator = new TtlSimulator(List.of(60), false);
        simulator.read(get(0, "/products/1"));
        simulator.write(SEC, "/products/1");
        simulator.read(get(2 * SEC, "/products/1"));

        assertThat(only(simulator).hits()).isEqualTo(1);
    }

    @Test
    void 같은_시각이면_넣은_순서대로_처리한다() {
        var simulator = new TtlSimulator(List.of(60), true);
        simulator.read(get(0, "/a"));     // miss
        simulator.read(get(0, "/a"));     // hit
        simulator.write(0, "/a");
        simulator.read(get(0, "/a"));     // 쓰기 뒤라 miss

        assertThat(only(simulator).hits()).isEqualTo(1);
    }

    @Test
    void 응답_해시가_캐시에_넣을_때와_다르면_stale_hit이다() {
        var simulator = new TtlSimulator(List.of(10), true);
        simulator.read(get(0, "/a", null, null, "v1"));          // miss, v1 저장
        simulator.read(get(SEC, "/a", null, null, "v1"));        // hit
        simulator.read(get(2 * SEC, "/a", null, null, "v2"));    // hit, 실제 데이터는 v2 → stale
        simulator.read(get(3 * SEC, "/a", null, null, "v2"));    // 캐시는 여전히 v1 → stale
        simulator.read(get(10 * SEC, "/a", null, null, "v2"));   // 만료 → miss, v2 저장
        simulator.read(get(11 * SEC, "/a", null, null, "v2"));   // hit

        Point point = only(simulator);
        assertThat(point.requests()).isEqualTo(6);
        assertThat(point.hits()).isEqualTo(4);
        assertThat(point.staleHits()).isEqualTo(2);
        assertThat(point.staleRate()).isEqualTo(2.0 / 6);
    }

    @Test
    void 해시가_한쪽이라도_없으면_stale로_세지_않는다() {
        var simulator = new TtlSimulator(List.of(10), true);
        simulator.read(get(0, "/a", null, null, null));
        simulator.read(get(SEC, "/a", null, null, "v2"));
        simulator.read(get(10 * SEC, "/a", null, null, "v1"));
        simulator.read(get(11 * SEC, "/a", null, null, null));

        assertThat(only(simulator).staleHits()).isZero();
    }

    @Test
    void 절감_시간은_hit_요청의_latency_합이고_없으면_0으로_센다() {
        var simulator = new TtlSimulator(List.of(60), true);
        simulator.read(get(0, "/a", 100, null, null));        // miss: 절감 없음
        simulator.read(get(SEC, "/a", 40, null, null));       // hit
        simulator.read(get(2 * SEC, "/a", null, null, null)); // hit, latency 모름
        simulator.read(get(3 * SEC, "/a", 25, null, null));   // hit

        assertThat(only(simulator).savedBackendMs()).isEqualTo(65);
    }

    @Test
    void 최대_메모리는_동시에_살아_있던_항목_수의_최대값_곱하기_평균_응답_크기다() {
        var simulator = new TtlSimulator(List.of(1, 60), true);
        simulator.read(get(0, "/a", null, 100, null));
        simulator.read(get(SEC, "/b", null, 200, null));      // 1초: /a는 막 만료 → 살아 있는 항목 1개
        simulator.read(get(SEC, "/c", null, null, null));     // 크기 모름: 평균에서 뺀다

        List<Point> points = simulator.results();
        // 평균 크기 (100 + 200) / 2 = 150
        assertThat(points.get(0).peakLiveKeys()).isEqualTo(2);    // 1초: /b, /c
        assertThat(points.get(0).peakMemoryBytes()).isEqualTo(300);
        assertThat(points.get(1).peakLiveKeys()).isEqualTo(3);    // 60초: /a, /b, /c
        assertThat(points.get(1).peakMemoryBytes()).isEqualTo(450);
    }

    @Test
    void 쓰기로_지운_항목은_동시_항목_수에서_빠진다() {
        var simulator = new TtlSimulator(List.of(60), true);
        simulator.read(get(0, "/a", null, 10, null));
        simulator.write(SEC, "/a");
        simulator.read(get(2 * SEC, "/b", null, 10, null));

        assertThat(only(simulator).peakLiveKeys()).isEqualTo(1);
    }

    @Test
    void 응답_크기를_하나도_모르면_메모리는_0이다() {
        var simulator = new TtlSimulator(List.of(60), true);
        simulator.read(get(0, "/a"));

        assertThat(only(simulator).peakMemoryBytes()).isZero();
    }

    @Test
    void 요청이_없으면_모든_비율이_0이다() {
        Point point = only(new TtlSimulator(List.of(60), true));

        assertThat(point.requests()).isZero();
        assertThat(point.hitRate()).isZero();
        assertThat(point.staleRate()).isZero();
        assertThat(point.peakMemoryBytes()).isZero();
    }

    @Test
    void TTL_후보는_1초_이상_오름차순_중복_없이_받는다() {
        assertThatThrownBy(() -> new TtlSimulator(List.of(), true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TtlSimulator(List.of(0, 5), true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TtlSimulator(List.of(5, 1), true)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new TtlSimulator(List.of(5, 5), true)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void 시간이_거꾸로_가는_요청은_받지_않는다() {
        var simulator = new TtlSimulator(List.of(60), true);
        simulator.read(get(10 * SEC, "/a"));

        assertThatThrownBy(() -> simulator.read(get(9 * SEC, "/a"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> simulator.write(9 * SEC, "/a")).isInstanceOf(IllegalArgumentException.class);
    }

    /**
     * 무작위 요청 2,000개를 아래의 느리지만 단순한 구현과 비교한다.
     * 손으로 다시 짠 구현도 이 테스트를 통과해야 한다.
     */
    @Test
    void 무작위_요청에서_단순한_구현과_같은_결과를_낸다() {
        List<Integer> ttls = List.of(1, 5, 10, 30, 60, 300);
        for (boolean invalidateOnWrite : new boolean[] {true, false}) {
            Random random = new Random(20261130L);
            List<Object> events = new ArrayList<>();
            long ts = 0;
            for (int i = 0; i < 2_000; i++) {
                ts += random.nextInt(4) * 700L;   // 같은 시각도 나오게
                String resource = "/items/" + random.nextInt(8);
                if (random.nextInt(10) == 0) {
                    events.add(new NaiveWrite(ts, resource));
                    continue;
                }
                String cacheKey = "GET " + resource + (random.nextBoolean() ? "" : "?lang=ko");
                Integer latency = random.nextInt(5) == 0 ? null : random.nextInt(200);
                Integer size = random.nextInt(5) == 0 ? null : 100 + random.nextInt(900);
                String hash = random.nextInt(5) == 0 ? null : "v" + random.nextInt(3);
                events.add(new Read(ts, cacheKey, resource, latency, size, hash));
            }

            var simulator = new TtlSimulator(ttls, invalidateOnWrite);
            for (Object event : events) {
                if (event instanceof Read read) {
                    simulator.read(read);
                } else if (event instanceof NaiveWrite write) {
                    simulator.write(write.tsMillis(), write.resourceKey());
                }
            }

            assertThat(simulator.results()).isEqualTo(naive(events, ttls, invalidateOnWrite));
        }
    }

    private record NaiveWrite(long tsMillis, String resourceKey) {
    }

    private record NaiveEntry(String resourceKey, long expiresAtMillis, String respHash) {
    }

    /** 비교용 단순 구현: 매번 전체 캐시를 훑는다 */
    private static List<Point> naive(List<Object> events, List<Integer> ttls, boolean invalidateOnWrite) {
        long requests = events.stream().filter(Read.class::isInstance).count();
        long sizeSum = 0;
        long sizeCount = 0;
        for (Object event : events) {
            if (event instanceof Read read && read.sizeBytes() != null) {
                sizeSum += read.sizeBytes();
                sizeCount++;
            }
        }
        long avgSize = sizeCount == 0 ? 0 : Math.round((double) sizeSum / sizeCount);

        List<Point> points = new ArrayList<>();
        for (int ttl : ttls) {
            Map<String, NaiveEntry> cache = new HashMap<>();
            long hits = 0;
            long staleHits = 0;
            long saved = 0;
            int peak = 0;
            for (Object event : events) {
                if (event instanceof NaiveWrite write) {
                    if (invalidateOnWrite) {
                        cache.values().removeIf(entry -> entry.resourceKey().equals(write.resourceKey()));
                    }
                    continue;
                }
                Read read = (Read) event;
                NaiveEntry entry = cache.get(read.cacheKey());
                if (entry != null && read.tsMillis() < entry.expiresAtMillis()) {
                    hits++;
                    saved += read.latencyMs() == null ? 0 : read.latencyMs();
                    if (read.respHash() != null && entry.respHash() != null
                            && !read.respHash().equals(entry.respHash())) {
                        staleHits++;
                    }
                    continue;
                }
                cache.put(read.cacheKey(),
                        new NaiveEntry(read.resourceKey(), read.tsMillis() + ttl * SEC, read.respHash()));
                int live = (int) cache.values().stream()
                        .filter(e -> e.expiresAtMillis() > read.tsMillis())
                        .count();
                peak = Math.max(peak, live);
            }
            points.add(new Point(ttl, requests, hits, staleHits, saved, peak, peak * avgSize));
        }
        return points;
    }
}
