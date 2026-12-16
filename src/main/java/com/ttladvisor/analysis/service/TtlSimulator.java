package com.ttladvisor.analysis.service;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * 패턴 하나의 요청을 시간순으로 재생해 TTL 후보마다 캐시 효과를 계산한다 (docs/DESIGN.md 5장).
 *
 * <p>쓰는 법: TTL 후보로 만든 뒤 요청을 시간순으로 {@link #read}·{@link #write}에 넣고, 마지막에 {@link #results()}를 부른다.
 * 로그를 한 번만 훑으면서 모든 후보를 동시에 재생한다 (후보마다 캐시 상태를 따로 둔다).
 *
 * <p>재생 규칙 (후보 TTL 하나마다):
 * <ol>
 *   <li>캐시 키에 살아 있는 항목이 없으면 miss. 응답을 캐시에 넣고 만료 시각 = 요청 시각 + TTL.
 *       hit은 만료 시각을 늘리지 않는다 (Redis {@code SET key value EX ttl}을 miss 때만 하는 캐시와 같다)</li>
 *   <li>만료 시각 전(만료 시각과 같으면 이미 만료)에 같은 캐시 키로 오면 hit</li>
 *   <li>같은 리소스 키에 쓰기가 오면 그 리소스의 캐시 항목을 모두 지운다 ({@code invalidateOnWrite}가 켜져 있을 때).
 *       예: {@code PUT /products/123}은 {@code GET /products/123?lang=ko}를 지운다</li>
 *   <li>hit인데 이번 응답의 {@code respHash}가 캐시에 넣을 때의 값과 다르면 stale hit (오래된 응답을 내준 것).
 *       둘 중 하나라도 해시가 없으면 알 수 없으니 stale로 세지 않는다</li>
 * </ol>
 *
 * <p>지표 (후보마다):
 * <ul>
 *   <li>hitRate = hit 수 / 읽기 요청 수 (stale hit 포함)</li>
 *   <li>staleRate = stale hit 수 / 읽기 요청 수 (사용자가 받은 응답 중 오래된 응답의 비율)</li>
 *   <li>savedBackendMs = hit 요청의 latency 합 (latency가 없는 요청은 0으로 센다)</li>
 *   <li>peakMemoryBytes = 동시에 살아 있던 캐시 항목 수의 최대값 × 평균 응답 크기 (크기를 아는 요청만 평균, 없으면 0)</li>
 * </ul>
 *
 * <p>어떤 요청을 읽기·쓰기로 넣을지(예: GET 2xx만 읽기)는 부르는 쪽이 정한다. 이 클래스는 넣어 준 요청만 재생한다.
 */
public final class TtlSimulator {

    /** 캐시 대상 읽기 요청 하나. latency·size·respHash는 로그에 없으면 null */
    public record Read(long tsMillis, String cacheKey, String resourceKey, Integer latencyMs, Integer sizeBytes,
                       String respHash) {

        public Read {
            Objects.requireNonNull(cacheKey, "cacheKey");
            Objects.requireNonNull(resourceKey, "resourceKey");
        }
    }

    /** TTL 후보 하나의 재생 결과 */
    public record Point(int ttlSec, long requests, long hits, long staleHits, long savedBackendMs, int peakLiveKeys,
                       long peakMemoryBytes) {

        public double hitRate() {
            return requests == 0 ? 0 : (double) hits / requests;
        }

        public double staleRate() {
            return requests == 0 ? 0 : (double) staleHits / requests;
        }
    }

    private final List<Replay> replays;
    private final boolean invalidateOnWrite;
    private long lastTsMillis = Long.MIN_VALUE;
    private long requests;
    private long knownSizeSum;
    private long knownSizeCount;

    /**
     * @param ttlsSec TTL 후보(초). 1 이상, 오름차순, 중복 없음
     * @param invalidateOnWrite 같은 리소스에 쓰기가 오면 캐시를 지울지
     */
    public TtlSimulator(List<Integer> ttlsSec, boolean invalidateOnWrite) {
        if (ttlsSec.isEmpty()) {
            throw new IllegalArgumentException("TTL 후보가 비어 있습니다");
        }
        for (int i = 0; i < ttlsSec.size(); i++) {
            int ttl = ttlsSec.get(i);
            if (ttl < 1) {
                throw new IllegalArgumentException("TTL 후보는 1초 이상이어야 합니다: " + ttl);
            }
            if (i > 0 && ttl <= ttlsSec.get(i - 1)) {
                throw new IllegalArgumentException("TTL 후보는 중복 없이 오름차순이어야 합니다: " + ttlsSec);
            }
        }
        this.replays = ttlsSec.stream().map(Replay::new).toList();
        this.invalidateOnWrite = invalidateOnWrite;
    }

    public void read(Read read) {
        advanceTo(read.tsMillis());
        requests++;
        if (read.sizeBytes() != null) {
            knownSizeSum += read.sizeBytes();
            knownSizeCount++;
        }
        for (Replay replay : replays) {
            replay.read(read);
        }
    }

    /** 리소스 키에 쓰기 요청(데이터 변경)이 왔다 */
    public void write(long tsMillis, String resourceKey) {
        Objects.requireNonNull(resourceKey, "resourceKey");
        advanceTo(tsMillis);
        if (!invalidateOnWrite) {
            return;
        }
        for (Replay replay : replays) {
            replay.invalidate(tsMillis, resourceKey);
        }
    }

    /** TTL 후보 오름차순 결과. 재생 도중에 불러도 그때까지의 결과를 준다 */
    public List<Point> results() {
        long avgSize = knownSizeCount == 0 ? 0 : Math.round((double) knownSizeSum / knownSizeCount);
        return replays.stream().map(replay -> replay.point(requests, avgSize)).toList();
    }

    private void advanceTo(long tsMillis) {
        if (tsMillis < lastTsMillis) {
            throw new IllegalArgumentException("요청은 시간순으로 넣어야 합니다: " + tsMillis + " < " + lastTsMillis);
        }
        lastTsMillis = tsMillis;
    }

    /** TTL 후보 하나의 캐시 상태 */
    private static final class Replay {

        private final int ttlSec;
        private final long ttlMillis;
        /** 지금 살아 있는 항목 (캐시 키 → 항목) */
        private final Map<String, Entry> live = new HashMap<>();
        /** 쓰기 무효화용: 리소스 키 → 살아 있는 캐시 키 */
        private final Map<String, Set<String>> keysByResource = new HashMap<>();
        /** 만료가 빠른 순. 이미 지운 항목도 남아 있을 수 있어 꺼낼 때 live와 같은지 확인한다 */
        private final PriorityQueue<Entry> expiries = new PriorityQueue<>(
                (a, b) -> Long.compare(a.expiresAtMillis, b.expiresAtMillis));
        private long hits;
        private long staleHits;
        private long savedBackendMs;
        private int peakLiveKeys;

        Replay(int ttlSec) {
            this.ttlSec = ttlSec;
            this.ttlMillis = ttlSec * 1000L;
        }

        void read(Read read) {
            expireUntil(read.tsMillis());
            Entry cached = live.get(read.cacheKey());
            if (cached != null) {
                hits++;
                if (read.latencyMs() != null) {
                    savedBackendMs += read.latencyMs();
                }
                if (read.respHash() != null && cached.respHash != null && !read.respHash().equals(cached.respHash)) {
                    staleHits++;
                }
                return;
            }
            Entry entry = new Entry(read.cacheKey(), read.resourceKey(), read.tsMillis() + ttlMillis,
                    read.respHash());
            live.put(entry.cacheKey, entry);
            keysByResource.computeIfAbsent(entry.resourceKey, key -> new HashSet<>()).add(entry.cacheKey);
            expiries.add(entry);
            peakLiveKeys = Math.max(peakLiveKeys, live.size());
        }

        void invalidate(long tsMillis, String resourceKey) {
            expireUntil(tsMillis);
            Set<String> keys = keysByResource.remove(resourceKey);
            if (keys != null) {
                keys.forEach(live::remove);
            }
        }

        /** 만료 시각이 지금 이하인 항목을 지운다 */
        private void expireUntil(long tsMillis) {
            while (!expiries.isEmpty() && expiries.peek().expiresAtMillis <= tsMillis) {
                Entry expired = expiries.poll();
                if (live.get(expired.cacheKey) == expired) {
                    live.remove(expired.cacheKey);
                    Set<String> keys = keysByResource.get(expired.resourceKey);
                    keys.remove(expired.cacheKey);
                    if (keys.isEmpty()) {
                        keysByResource.remove(expired.resourceKey);
                    }
                }
            }
        }

        Point point(long requests, long avgSizeBytes) {
            return new Point(ttlSec, requests, hits, staleHits, savedBackendMs, peakLiveKeys,
                    peakLiveKeys * avgSizeBytes);
        }
    }

    private static final class Entry {

        private final String cacheKey;
        private final String resourceKey;
        private final long expiresAtMillis;
        private final String respHash;

        Entry(String cacheKey, String resourceKey, long expiresAtMillis, String respHash) {
            this.cacheKey = cacheKey;
            this.resourceKey = resourceKey;
            this.expiresAtMillis = expiresAtMillis;
            this.respHash = respHash;
        }
    }
}
