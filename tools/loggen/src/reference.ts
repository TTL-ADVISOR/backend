/**
 * 정답 파일의 TTL 범위를 정할 때 쓰는 참고용 간이 분석기 (DESIGN 5장, B9 TtlSimulator·B10 TtlRecommender와 같은 규칙).
 *
 * 백엔드 TtlSimulator(B9)·TtlRecommender(B10)를 대신하지 않는다. 시나리오 설정을 바꿨을 때 정답이
 * 여전히 맞는지 보고, 백엔드 추천기와 독립된 두 번째 구현으로 결과를 맞대 보는 용도다.
 * 생성기가 아는 엔드포인트 이름으로 묶으므로 경로 정규화(B5)는 하지 않는다.
 */
import { resourceKey, type LoggenConfig } from "./config.ts";
import { generateEvents, type LogEvent } from "./generator.ts";
import type { ExpectedResult, Verdict } from "./scenarios.ts";

export type AnalysisParams = ExpectedResult["analysisParams"];

/** API.md 4-1 기본값 */
export const DEFAULT_ANALYSIS_PARAMS: AnalysisParams = {
  candidateTtlsSec: [1, 5, 10, 30, 60, 120, 300, 600, 1800, 3600, 21600, 86400],
  maxStalenessSec: null,
  maxStaleRate: 0.01,
  kneeRatio: 0.9,
  minRequestCount: 100,
  minHitRate: 0.1,
};

export interface TtlPoint {
  ttlSec: number;
  hitRate: number;
  /** stale hit / 읽기 요청 */
  staleRate: number;
}

export interface EndpointAnalysis {
  endpoint: string;
  /** 캐시 대상 요청 수 (GET 2xx) */
  requestCount: number;
  writeCount: number;
  /** 쓰기 / (읽기 + 쓰기) */
  writeRatio: number;
  uniqueKeys: number;
  /** 로그 기간 때문에 빠지지 않은 후보만, TTL 오름차순 */
  points: TtlPoint[];
  excludedTtlsSec: number[];
  verdict: Verdict;
  recommendedTtlSec: number | null;
  /** 필터를 통과한 후보 중 최대 히트율 (판정이 INSUFFICIENT_DATA거나 통과 후보가 없으면 null) */
  maxHitRate: number | null;
}

/** 부동소수 비교 오차 (TtlRecommender와 같은 값) */
const EPSILON = 1e-9;

interface CacheEntry {
  storedSeq: number;
  expiresAtMs: number;
  hash: string | null;
}

class TtlReplay {
  readonly ttlSec: number;
  private readonly ttlMs: number;
  private readonly entries = new Map<string, CacheEntry>();
  hits = 0;
  staleHits = 0;

  constructor(ttlSec: number) {
    this.ttlSec = ttlSec;
    this.ttlMs = ttlSec * 1000;
  }

  /** DESIGN 5장 1~4단계 */
  read(cacheKey: string, seq: number, tsMs: number, hash: string | null, lastWriteSeq: number): void {
    const entry = this.entries.get(cacheKey);
    // 만료 전이고, 저장한 뒤 같은 리소스 키에 쓰기가 없었으면 hit
    if (entry !== undefined && tsMs < entry.expiresAtMs && lastWriteSeq < entry.storedSeq) {
      this.hits++;
      // 캐시된 바디와 지금 실제 바디가 다르면 stale hit
      if (hash !== null && entry.hash !== null && hash !== entry.hash) {
        this.staleHits++;
      }
      return;
    }
    // miss → 저장, 만료 시각 = 지금 + TTL
    this.entries.set(cacheKey, { storedSeq: seq, expiresAtMs: tsMs + this.ttlMs, hash });
  }
}

class EndpointReplay {
  readonly name: string;
  readonly replays: TtlReplay[];
  private readonly lastWriteSeq = new Map<string, number>();
  private readonly keys = new Set<string>();
  reads = 0;
  writes = 0;

  constructor(name: string, candidates: number[]) {
    this.name = name;
    this.replays = candidates.map((ttl) => new TtlReplay(ttl));
  }

  add(event: LogEvent, seq: number): void {
    if (event.method === "GET" && event.status >= 200 && event.status < 300) {
      this.reads++;
      const cacheKey = `${event.method} ${event.path}`;
      this.keys.add(cacheKey);
      const lastWrite = this.lastWriteSeq.get(resourceKey(event.path)) ?? -1;
      for (const replay of this.replays) {
        replay.read(cacheKey, seq, event.tsMs, event.respHash, lastWrite);
      }
    } else if (["POST", "PUT", "PATCH", "DELETE"].includes(event.method)) {
      this.writes++;
      this.lastWriteSeq.set(resourceKey(event.path), seq);
    }
  }

  get uniqueKeys(): number {
    return this.keys.size;
  }
}

export class ReferenceAnalyzer {
  private readonly params: AnalysisParams;
  private readonly endpoints = new Map<string, EndpointReplay>();
  private seq = 0;
  private firstTsMs = Number.POSITIVE_INFINITY;
  private lastTsMs = Number.NEGATIVE_INFINITY;

  constructor(params: AnalysisParams = DEFAULT_ANALYSIS_PARAMS) {
    this.params = params;
  }

  /** 로그를 ts 순서대로 넣는다 */
  add(event: LogEvent): void {
    this.firstTsMs = Math.min(this.firstTsMs, event.tsMs);
    this.lastTsMs = Math.max(this.lastTsMs, event.tsMs);
    let endpoint = this.endpoints.get(event.endpoint);
    if (endpoint === undefined) {
      endpoint = new EndpointReplay(event.endpoint, this.params.candidateTtlsSec);
      this.endpoints.set(event.endpoint, endpoint);
    }
    endpoint.add(event, this.seq++);
  }

  /** 다 넣은 뒤 판정한다 */
  finish(): EndpointAnalysis[] {
    const halfDurationSec = (this.lastTsMs - this.firstTsMs) / 1000 / 2;
    return [...this.endpoints.values()].map((endpoint) => this.judge(endpoint, halfDurationSec));
  }

  private judge(endpoint: EndpointReplay, halfDurationSec: number): EndpointAnalysis {
    const { params } = this;
    // 로그 기간의 절반을 넘는 후보는 뺀다
    const kept = endpoint.replays.filter((replay) => replay.ttlSec <= halfDurationSec);
    const points: TtlPoint[] = kept.map((replay) => ({
      ttlSec: replay.ttlSec,
      hitRate: ratio(replay.hits, endpoint.reads),
      staleRate: ratio(replay.staleHits, endpoint.reads),
    }));
    const base = {
      endpoint: endpoint.name,
      requestCount: endpoint.reads,
      writeCount: endpoint.writes,
      writeRatio: ratio(endpoint.writes, endpoint.reads + endpoint.writes),
      uniqueKeys: endpoint.uniqueKeys,
      points,
      excludedTtlsSec: endpoint.replays.filter((replay) => replay.ttlSec > halfDurationSec).map((replay) => replay.ttlSec),
    };

    // 요청이 적거나 평가할 후보가 없으면 판단하지 않는다
    if (endpoint.reads < params.minRequestCount || points.length === 0) {
      return { ...base, verdict: "INSUFFICIENT_DATA", recommendedTtlSec: null, maxHitRate: null };
    }
    // 추천 규칙 1: TTL ≤ maxStaleness, staleRate ≤ maxStaleRate
    const allowed = points.filter((point) =>
      (params.maxStalenessSec === null || point.ttlSec <= params.maxStalenessSec)
      && point.staleRate <= params.maxStaleRate + EPSILON);
    if (allowed.length === 0) {
      return { ...base, verdict: "DONT_CACHE", recommendedTtlSec: null, maxHitRate: null };
    }
    const maxHitRate = Math.max(...allowed.map((point) => point.hitRate));
    if (maxHitRate < params.minHitRate - EPSILON) {
      return { ...base, verdict: "DONT_CACHE", recommendedTtlSec: null, maxHitRate };
    }
    // 추천 규칙 2: 최대 히트율의 kneeRatio에 처음 도달하는 가장 작은 TTL
    const knee = allowed.find((point) => point.hitRate >= params.kneeRatio * maxHitRate - EPSILON)!;
    return { ...base, verdict: "CACHE", recommendedTtlSec: knee.ttlSec, maxHitRate };
  }
}

/** 설정으로 로그를 만들면서 바로 재생한다 (파일을 거치지 않음). 판정은 finish()로 */
export function replayConfig(config: LoggenConfig, params: AnalysisParams = DEFAULT_ANALYSIS_PARAMS): ReferenceAnalyzer {
  const analyzer = new ReferenceAnalyzer(params);
  for (const event of generateEvents(config)) {
    analyzer.add(event);
  }
  return analyzer;
}

function ratio(numerator: number, denominator: number): number {
  return denominator === 0 ? 0 : numerator / denominator;
}
