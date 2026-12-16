import { renderPath, resourceKey, withQuery, type EndpointConfig, type LoggenConfig } from "./config.ts";
import { hash64, Rng, sampleInt, toHex64, WeightedPicker, ZipfSampler } from "./random.ts";

/** 생성한 요청 하나. endpoint, resourceId, isWrite는 검증·보정용이고 로그 줄에는 나오지 않는다 */
export interface LogEvent {
  endpoint: string;
  resourceId: number;
  isWrite: boolean;
  tsMs: number;
  method: string;
  path: string;
  status: number;
  latencyMs: number;
  size: number;
  /** 쓰기 응답은 null (줄에서 생략) */
  respHash: string | null;
}

/**
 * 요청을 시각 순서대로 하나씩 만든다 (제너레이터라서 100만 줄이어도 메모리에 쌓지 않는다).
 *
 * 1. 요청 시각: [start, start + duration) 균등분포에서 requests개를 뽑아 정렬한 것과 같은 분포를
 *    정렬 없이 앞에서부터 만든다 (순서통계량 재귀).
 * 2. 엔드포인트: weight 비중으로 고른다.
 * 3. 리소스: Zipf(resources, zipfExponent)로 고른다.
 * 4. 읽기/쓰기: writeRatio 확률로 쓰기. 쓰기는 같은 리소스 키(쿼리 없는 경로)로 보내고 데이터 버전을 올린다.
 * 5. 데이터 변경: 리소스마다 평균 changeIntervalSec 간격의 포아송 과정으로 버전이 오른다.
 *    필요할 때(그 리소스에 요청이 올 때)만 따라잡아 계산하므로 리소스 상태만 메모리에 둔다.
 * 6. respHash·size: (시드, 엔드포인트, 리소스, 쿼리, 버전)의 해시로 정한다 — 같은 바디면 같은 해시·크기.
 */
export function* generateEvents(config: LoggenConfig): Generator<LogEvent> {
  const rng = new Rng(config.seed);
  const startMs = Date.parse(config.start);
  const durationMs = Math.round(config.durationSec * 1000);
  const endpoints = config.endpoints.map((endpoint) => new EndpointState(endpoint, config.seed));
  const picker = new WeightedPicker(endpoints.map((state) => [state, state.config.weight] as const));

  // 균등분포 표본 n개의 최댓값은 V^(1/n), 그 아래 k개는 [0, 최댓값]의 균등분포이므로
  // y_k = y_(k+1) · V^(1/k)로 큰 값부터 차례로 나온다. 1 - y는 작은 값부터 나온다.
  let y = 1;
  for (let k = config.requests; k >= 1; k--) {
    y *= Math.pow(rng.nextOpen(), 1 / k);
    const offsetMs = Math.min(Math.floor((1 - y) * durationMs), durationMs - 1);
    yield picker.pick(rng.next()).nextEvent(startMs + offsetMs, rng);
  }
}

class EndpointState {
  readonly config: EndpointConfig;
  private readonly seed: number;
  private readonly zipf: ZipfSampler;
  private readonly writeMethod: WeightedPicker<string>;
  private readonly variants: string[];
  private readonly changeIntervalMs: number | null;
  /** 리소스별 데이터 버전 */
  private readonly versions: Uint32Array;
  /** 리소스별 다음 데이터 변경 시각. NaN = 아직 요청이 오지 않은 리소스 */
  private readonly nextChangeAt: Float64Array;

  constructor(config: EndpointConfig, seed: number) {
    this.config = config;
    this.seed = seed;
    this.zipf = new ZipfSampler(config.resources, config.zipfExponent);
    this.writeMethod = new WeightedPicker(Object.entries(config.writeMethods ?? { PUT: 1 }));
    this.variants = config.queryVariants ?? [""];
    this.changeIntervalMs = config.changeIntervalSec === null ? null : config.changeIntervalSec * 1000;
    this.versions = new Uint32Array(config.resources);
    this.nextChangeAt = new Float64Array(config.resources).fill(Number.NaN);
  }

  nextEvent(tsMs: number, rng: Rng): LogEvent {
    const id = this.zipf.sample(rng.next());
    this.catchUpChanges(id - 1, tsMs, rng);
    const isWrite = this.config.writeRatio > 0 && rng.next() < this.config.writeRatio;
    const latencyMs = sampleInt(this.config.latencyMs, rng.nextOpen(), rng.next());
    const readPath = renderPath(this.config.path, id);

    if (isWrite) {
      this.versions[id - 1] += 1;
      const method = this.writeMethod.pick(rng.next());
      const status = method === "DELETE" ? 204 : method === "POST" ? 201 : 200;
      const size = method === "DELETE" ? 0 : this.body(id, "").size;
      return {
        endpoint: this.config.name, resourceId: id, isWrite, tsMs, method,
        path: resourceKey(readPath), status, latencyMs, size, respHash: null,
      };
    }

    const variant = this.variants.length === 1 ? this.variants[0] : this.variants[Math.floor(rng.next() * this.variants.length)];
    const body = this.body(id, variant);
    return {
      endpoint: this.config.name, resourceId: id, isWrite, tsMs, method: "GET",
      path: withQuery(readPath, variant), status: 200, latencyMs, size: body.size, respHash: body.hash,
    };
  }

  /** 지난번 요청 이후 tsMs까지 일어난 데이터 변경을 반영한다 */
  private catchUpChanges(index: number, tsMs: number, rng: Rng): void {
    if (this.changeIntervalMs === null) {
      return;
    }
    if (Number.isNaN(this.nextChangeAt[index])) {
      // 지수 분포는 기억이 없으므로 처음 본 시각부터 다음 변경까지의 간격을 새로 뽑아도 분포가 같다
      this.nextChangeAt[index] = tsMs + rng.exponential(this.changeIntervalMs);
      return;
    }
    while (this.nextChangeAt[index] <= tsMs) {
      this.versions[index] += 1;
      this.nextChangeAt[index] += rng.exponential(this.changeIntervalMs);
    }
  }

  private body(id: number, variant: string): { hash: string; size: number } {
    const digest = hash64(`${this.seed}|${this.config.name}|${id}|${variant}|${this.versions[id - 1]}`);
    const u1 = (digest[0] + 1) / 4294967296;
    const u2 = digest[1] / 4294967296;
    return { hash: toHex64(digest), size: sampleInt(this.config.sizeBytes, u1, u2) };
  }
}
