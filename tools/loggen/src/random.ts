/**
 * 시드를 줄 수 있는 난수와 분포.
 *
 * Math.random은 시드를 정할 수 없어서 쓰지 않는다. 같은 시드와 같은 설정이면 출력이 바이트 단위로 같아야 한다.
 */

const UINT32_RANGE = 4294967296;

/** sfc32 — 상태 128비트, 32비트 연산만 쓰는 빠른 PRNG. 시드는 splitmix32로 펼친다. */
export class Rng {
  private a: number;
  private b: number;
  private c: number;
  private d: number;

  constructor(seed: number) {
    let state = seed >>> 0;
    const splitmix32 = (): number => {
      state = (state + 0x9e3779b9) | 0;
      let z = state;
      z = Math.imul(z ^ (z >>> 16), 0x85ebca6b);
      z = Math.imul(z ^ (z >>> 13), 0xc2b2ae35);
      return (z ^ (z >>> 16)) >>> 0;
    };
    this.a = splitmix32();
    this.b = splitmix32();
    this.c = splitmix32();
    this.d = splitmix32();
    // 첫 몇 개 출력은 시드와 상관이 남아 있으므로 버린다
    for (let i = 0; i < 12; i++) {
      this.nextUint32();
    }
  }

  nextUint32(): number {
    const t = (((this.a + this.b) | 0) + this.d) | 0;
    this.d = (this.d + 1) | 0;
    this.a = this.b ^ (this.b >>> 9);
    this.b = (this.c + (this.c << 3)) | 0;
    this.c = (this.c << 21) | (this.c >>> 11);
    this.c = (this.c + t) | 0;
    return t >>> 0;
  }

  /** [0, 1) */
  next(): number {
    return this.nextUint32() / UINT32_RANGE;
  }

  /** (0, 1] — log나 거듭제곱근에 0이 들어가지 않게 할 때 쓴다 */
  nextOpen(): number {
    return (this.nextUint32() + 1) / UINT32_RANGE;
  }

  /** 평균이 mean인 지수 분포 (포아송 과정의 간격) */
  exponential(mean: number): number {
    return -mean * Math.log(this.nextOpen());
  }
}

/** 문자열 → 64비트 해시 (cyrb53을 64비트로 늘린 형태). 암호용이 아니다. */
export function hash64(text: string): [number, number] {
  let h1 = 0xdeadbeef;
  let h2 = 0x41c6ce57;
  for (let i = 0; i < text.length; i++) {
    const ch = text.charCodeAt(i);
    h1 = Math.imul(h1 ^ ch, 2654435761);
    h2 = Math.imul(h2 ^ ch, 1597334677);
  }
  h1 = Math.imul(h1 ^ (h1 >>> 16), 2246822507);
  h1 ^= Math.imul(h2 ^ (h2 >>> 13), 3266489909);
  h2 = Math.imul(h2 ^ (h2 >>> 16), 2246822507);
  h2 ^= Math.imul(h1 ^ (h1 >>> 13), 3266489909);
  return [h2 >>> 0, h1 >>> 0];
}

export function toHex64([high, low]: [number, number]): string {
  return high.toString(16).padStart(8, "0") + low.toString(16).padStart(8, "0");
}

/**
 * Zipf 분포: 순위 k(1..n)가 뽑힐 확률 ∝ 1 / k^s.
 * s = 0이면 균등, s ≈ 1이면 상위 몇 개에 요청이 몰리는 흔한 인기 분포.
 */
export class ZipfSampler {
  private readonly cdf: Float64Array;

  constructor(n: number, exponent: number) {
    this.cdf = new Float64Array(n);
    let sum = 0;
    for (let k = 1; k <= n; k++) {
      sum += 1 / k ** exponent;
      this.cdf[k - 1] = sum;
    }
    for (let i = 0; i < n; i++) {
      this.cdf[i] = this.cdf[i] / sum;
    }
    this.cdf[n - 1] = 1;
  }

  /** 순위 k가 뽑힐 확률 */
  probability(rank: number): number {
    return rank === 1 ? this.cdf[0] : this.cdf[rank - 1] - this.cdf[rank - 2];
  }

  /** u ∈ [0, 1) → 순위 1..n (1이 가장 인기) */
  sample(u: number): number {
    let low = 0;
    let high = this.cdf.length - 1;
    while (low < high) {
      const mid = (low + high) >>> 1;
      if (this.cdf[mid] > u) {
        high = mid;
      } else {
        low = mid + 1;
      }
    }
    return low + 1;
  }
}

/** 가중치로 항목 고르기 (항목 수가 적을 때용, 선형 탐색) */
export class WeightedPicker<T> {
  private readonly items: readonly T[];
  private readonly cumulative: number[];

  constructor(entries: ReadonlyArray<readonly [T, number]>) {
    const total = entries.reduce((sum, [, weight]) => sum + weight, 0);
    let running = 0;
    this.items = entries.map(([item]) => item);
    this.cumulative = entries.map(([, weight]) => {
      running += weight / total;
      return running;
    });
    this.cumulative[this.cumulative.length - 1] = 1;
  }

  /** u ∈ [0, 1) */
  pick(u: number): T {
    for (let i = 0; i < this.cumulative.length; i++) {
      if (u < this.cumulative[i]) {
        return this.items[i];
      }
    }
    return this.items[this.items.length - 1];
  }
}

export type Distribution =
  | { dist: "fixed"; value: number }
  | { dist: "uniform"; min: number; max: number }
  | { dist: "lognormal"; median: number; sigma: number; max?: number };

export const MAX_INT32 = 2147483647;

/**
 * 분포에서 0 이상 32비트 정수 하나를 뽑는다 (DESIGN 4장: latencyMs, size는 0 이상 32비트 정수).
 * u1 ∈ (0, 1], u2 ∈ [0, 1). 난수 대신 해시에서 만든 값을 넣으면 같은 입력에 늘 같은 값이 나온다.
 */
export function sampleInt(distribution: Distribution, u1: number, u2: number): number {
  let value: number;
  switch (distribution.dist) {
    case "fixed":
      value = distribution.value;
      break;
    case "uniform":
      value = distribution.min + Math.floor((distribution.max - distribution.min + 1) * u2);
      value = Math.min(value, distribution.max);
      break;
    case "lognormal": {
      // Box-Muller로 표준정규 z를 만든 뒤 median * e^(sigma * z)
      const z = Math.sqrt(-2 * Math.log(u1)) * Math.cos(2 * Math.PI * u2);
      value = distribution.median * Math.exp(distribution.sigma * z);
      if (distribution.max !== undefined) {
        value = Math.min(value, distribution.max);
      }
      break;
    }
  }
  return Math.min(Math.max(Math.round(value), 0), MAX_INT32);
}
