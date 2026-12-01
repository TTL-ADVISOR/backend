package com.ttladvisor.analysis.service;

import com.ttladvisor.upload.service.PathNormalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 업로드의 요청 로그를 시간순으로 받아 패턴별로 묶고, 시뮬레이션과 추천까지 끝낸다 (DESIGN.md 5장).
 * DB를 모르는 객체다. 분석 한 번에 하나 만들어 {@link #accept}에 모두 넣은 뒤 {@link #finish()}를 부른다.
 *
 * <ul>
 *   <li>읽기 = GET이면서 2xx. 쓰기 = POST·PUT·PATCH·DELETE이면서 status 400 미만 (실패한 쓰기는 데이터를 바꾸지 않는다)</li>
 *   <li>패턴은 {@code normalize("GET", 리소스 키)}로 정한다. 쓰기도 같은 식이라 그 리소스의 GET 패턴에 속한다</li>
 *   <li>255자(컬럼 길이)를 넘는 패턴은 자른다</li>
 *   <li>읽기가 하나도 없는 패턴은 결과에 넣지 않는다</li>
 * </ul>
 */
public final class LogAnalyzer {

    private static final Set<String> WRITE_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    /** 요청 로그 한 줄 */
    public record Entry(long tsMillis, String method, String resourceKey, String cacheKey, int status,
                        Integer latencyMs, Integer sizeBytes, String respHash) {
    }

    /** 패턴 하나의 분석 결과. points는 TTL 오름차순 */
    public record EndpointAnalysis(String method, String pattern, int requestCount, int uniqueKeys, double writeRatio,
                                   Double avgLatencyMs, Integer medianChangeIntervalSec, Integer maxStalenessSec,
                                   TtlRecommender.Recommendation recommendation, List<TtlSimulator.Point> points) {
    }

    /** 패턴이 너무 많다 (경로의 변수 부분이 자동 규칙에 걸리지 않는 경우) */
    public static class TooManyPatternsException extends RuntimeException {
        public TooManyPatternsException(int max) {
            super("패턴이 " + max + "개를 넘었습니다");
        }
    }

    private final AnalysisParams params;
    private final PathNormalizer normalizer;
    private final int maxPatterns;
    private final Map<String, Group> groups = new LinkedHashMap<>();

    public LogAnalyzer(AnalysisParams params, PathNormalizer normalizer, int maxPatterns) {
        this.params = params;
        this.normalizer = normalizer;
        this.maxPatterns = maxPatterns;
    }

    /** 요청은 시간순으로 넣는다 */
    public void accept(Entry entry) {
        boolean read = entry.method().equals("GET") && entry.status() >= 200 && entry.status() < 300;
        boolean write = WRITE_METHODS.contains(entry.method()) && entry.status() < 400;
        if (!read && !write) {
            return;
        }
        Group group = groupOf(entry.resourceKey());
        if (read) {
            group.read(entry);
        } else {
            group.write(entry);
        }
    }

    /** 요청 수가 많은 순(같으면 패턴 이름 순) 결과 */
    public List<EndpointAnalysis> finish() {
        TtlRecommender recommender = new TtlRecommender(params.recommenderParams());
        return groups.values().stream()
                .filter(group -> group.reads > 0)
                .map(group -> group.result(recommender))
                .sorted(Comparator.comparingInt(EndpointAnalysis::requestCount).reversed()
                        .thenComparing(EndpointAnalysis::pattern))
                .toList();
    }

    private Group groupOf(String resourceKey) {
        String pattern = normalizer.normalize("GET", resourceKey);
        if (pattern.length() > PathNormalizer.MAX_PATTERN_LENGTH) {
            pattern = pattern.substring(0, PathNormalizer.MAX_PATTERN_LENGTH);
        }
        Group group = groups.get(pattern);
        if (group == null) {
            if (groups.size() >= maxPatterns) {
                throw new TooManyPatternsException(maxPatterns);
            }
            group = new Group(pattern);
            groups.put(pattern, group);
        }
        return group;
    }

    private final class Group {
        private final String pattern;
        /** 평가할 TTL 후보가 하나도 없으면 시뮬레이션하지 않는다 */
        private final TtlSimulator simulator;
        private final Set<String> cacheKeys = new HashSet<>();
        private int reads;
        private long writes;
        private long latencySum;
        private long latencyCount;
        private boolean hasHash;
        /** 변경 주기: 응답 해시가 있으면 캐시 키별 해시 변화, 없으면 리소스별 쓰기 */
        private final Map<String, String> lastHash = new HashMap<>();
        private final Intervals hashChanges = new Intervals();
        private final Intervals writeChanges = new Intervals();

        private Group(String pattern) {
            this.pattern = pattern;
            this.simulator = params.candidateTtlsSec().isEmpty()
                    ? null
                    : new TtlSimulator(params.candidateTtlsSec(), params.invalidateOnWrite());
        }

        private void read(Entry e) {
            reads++;
            cacheKeys.add(e.cacheKey());
            if (e.latencyMs() != null) {
                latencySum += e.latencyMs();
                latencyCount++;
            }
            if (e.respHash() != null) {
                hasHash = true;
                String previous = lastHash.put(e.cacheKey(), e.respHash());
                if (previous != null && !previous.equals(e.respHash())) {
                    hashChanges.changed(e.cacheKey(), e.tsMillis());
                }
            }
            if (simulator != null) {
                simulator.read(new TtlSimulator.Read(e.tsMillis(), e.cacheKey(), e.resourceKey(), e.latencyMs(),
                        e.sizeBytes(), e.respHash()));
            }
        }

        private void write(Entry e) {
            writes++;
            writeChanges.changed(e.resourceKey(), e.tsMillis());
            if (simulator != null) {
                simulator.write(e.tsMillis(), e.resourceKey());
            }
        }

        private EndpointAnalysis result(TtlRecommender recommender) {
            double writeRatio = (double) writes / (reads + writes);
            Integer maxStaleness = params.maxStalenessFor("GET", pattern);
            List<TtlSimulator.Point> points = simulator == null ? List.of() : simulator.results();
            var recommendation = recommender.recommend(reads, writeRatio, maxStaleness,
                    points.stream().map(TtlRecommender.Candidate::from).toList(), params.excludedTtlsSec());
            return new EndpointAnalysis("GET", pattern, reads, cacheKeys.size(), writeRatio,
                    latencyCount == 0 ? null : (double) latencySum / latencyCount,
                    (hasHash ? hashChanges : writeChanges).medianSeconds(), maxStaleness, recommendation, points);
        }
    }

    /** 대상(캐시 키·리소스)마다 연속한 변경 사이의 간격을 모아 중앙값을 낸다 */
    private static final class Intervals {
        private final Map<String, Long> lastChangeAt = new HashMap<>();
        private final List<Long> millis = new ArrayList<>();

        void changed(String target, long tsMillis) {
            Long previous = lastChangeAt.put(target, tsMillis);
            if (previous != null) {
                millis.add(tsMillis - previous);
            }
        }

        Integer medianSeconds() {
            if (millis.isEmpty()) {
                return null;
            }
            List<Long> sorted = new ArrayList<>(millis);
            Collections.sort(sorted);
            int middle = sorted.size() / 2;
            double median = sorted.size() % 2 == 1
                    ? sorted.get(middle)
                    : (sorted.get(middle - 1) + sorted.get(middle)) / 2.0;
            return (int) Math.min(Integer.MAX_VALUE, Math.round(median / 1000));
        }
    }
}
