import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { Writable } from "node:stream";
import { describe, it } from "node:test";
import { loadConfig, parseConfig, resourceKey, type LoggenConfig } from "../src/config.ts";
import { generateEvents, type LogEvent } from "../src/generator.ts";
import { toJsonLine, writeJsonLines } from "../src/jsonl.ts";
import { ZipfSampler } from "../src/random.ts";
import { scenarioConfigPath, scenarioNames } from "../src/scenarios.ts";
import { validateLine } from "../src/validate.ts";

const BASE = {
  seed: 7,
  start: "2026-11-23T00:00:00.000Z",
  durationSec: 3600,
  requests: 40_000,
  endpoints: [
    {
      name: "hot", weight: 3, path: "/api/items/{id}", queryVariants: ["", "lang=en"], resources: 100,
      zipfExponent: 1.1, writeRatio: 0.2, writeMethods: { PUT: 3, DELETE: 1 }, changeIntervalSec: null,
      latencyMs: { dist: "lognormal", median: 40, sigma: 0.5 }, sizeBytes: { dist: "uniform", min: 100, max: 200 },
    },
    {
      name: "cold", weight: 1, path: "/api/groups/{id}", resources: 5, zipfExponent: 0, writeRatio: 0,
      changeIntervalSec: 100, latencyMs: { dist: "fixed", value: 5 }, sizeBytes: { dist: "fixed", value: 10 },
    },
  ],
};

const config = (patch: object = {}): LoggenConfig => parseConfig({ ...structuredClone(BASE), ...patch });
const events = (c: LoggenConfig): LogEvent[] => [...generateEvents(c)];
const digest = (c: LoggenConfig): string => {
  const hash = createHash("sha256");
  for (const event of generateEvents(c)) hash.update(toJsonLine(event) + "\n");
  return hash.digest("hex");
};
const near = (actual: number, expected: number, tolerance: number, label: string) =>
  assert.ok(Math.abs(actual - expected) <= tolerance, `${label}: ${actual} (기대 ${expected}±${tolerance})`);

describe("결정성", () => {
  it("같은 설정·시드면 출력이 바이트 단위로 같다", () => {
    assert.equal(digest(config()), digest(config()));
  });
  it("시드가 다르면 출력이 다르다", () => {
    assert.notEqual(digest(config()), digest(config({ seed: 8 })));
  });
});

describe("출력 형식 (DESIGN 4장)", () => {
  for (const name of scenarioNames()) {
    it(`${name} 시나리오의 모든 줄이 파서 규칙을 지킨다`, () => {
      const c = loadConfig(scenarioConfigPath(name));
      let lines = 0;
      for (const event of generateEvents(c)) {
        const line = toJsonLine(event);
        assert.equal(validateLine(line), null, line);
        lines++;
      }
      assert.equal(lines, c.requests);
    });
  }

  it("ts는 오름차순이고 기간 안에 있다", () => {
    const c = config();
    const start = Date.parse(c.start);
    let previous = start;
    for (const event of generateEvents(c)) {
      assert.ok(event.tsMs >= previous && event.tsMs < start + c.durationSec * 1000);
      previous = event.tsMs;
    }
  });

  it("writeJsonLines는 느린 스트림에서도 모든 줄을 순서대로 쓴다", async () => {
    const chunks: string[] = [];
    const slow = new Writable({
      highWaterMark: 16,
      write(chunk, _encoding, done) {
        chunks.push(chunk.toString());
        setImmediate(done);
      },
    });
    const c = config({ requests: 3000 });
    const result = await writeJsonLines(generateEvents(c), slow);
    assert.equal(result.lines, 3000);
    assert.equal(chunks.join(""), events(c).map((e) => toJsonLine(e) + "\n").join(""));
    assert.equal(result.bytes, Buffer.byteLength(chunks.join("")));
  });
});

describe("분포가 설정대로 나온다", () => {
  const all = events(config());
  const hot = all.filter((e) => e.endpoint === "hot");

  it("엔드포인트 비중", () => near(hot.length / all.length, 0.75, 0.01, "hot 비중"));

  it("쓰기 비율과 메서드 비중", () => {
    const writes = hot.filter((e) => e.isWrite);
    near(writes.length / hot.length, 0.2, 0.01, "쓰기 비율");
    near(writes.filter((e) => e.method === "PUT").length / writes.length, 0.75, 0.03, "PUT 비중");
    assert.ok(all.filter((e) => e.endpoint === "cold").every((e) => !e.isWrite));
  });

  it("쓰기는 쿼리 없는 같은 리소스 키로 가고 respHash가 없다", () => {
    for (const e of hot.filter((e) => e.isWrite)) {
      assert.equal(e.path, resourceKey(`/api/items/${e.resourceId}`));
      assert.equal(e.respHash, null);
      assert.ok(["PUT", "DELETE"].includes(e.method));
    }
  });

  it("리소스 인기는 Zipf를 따른다", () => {
    const zipf = new ZipfSampler(100, 1.1);
    for (const rank of [1, 2, 10]) {
      near(hot.filter((e) => e.resourceId === rank).length / hot.length, zipf.probability(rank), 0.008, `순위 ${rank}`);
    }
    const cold = all.filter((e) => e.endpoint === "cold");
    near(cold.filter((e) => e.resourceId === 5).length / cold.length, 0.2, 0.02, "균등(s=0)");
  });

  it("쿼리 변형은 고르게, latency 중앙값과 size 범위는 설정대로", () => {
    const reads = hot.filter((e) => !e.isWrite);
    near(reads.filter((e) => e.path.endsWith("?lang=en")).length / reads.length, 0.5, 0.015, "쿼리 변형");
    const latencies = hot.map((e) => e.latencyMs).sort((a, b) => a - b);
    near(latencies[latencies.length >> 1], 40, 2, "latency 중앙값");
    assert.ok(reads.every((e) => e.size >= 100 && e.size <= 200));
  });

  it("respHash는 쓰기가 오면 바뀌고, 아니면 같은 키에서 유지된다", () => {
    const current = new Map<string, string>();
    for (const e of hot) {
      if (e.isWrite) {
        for (const key of [...current.keys()]) if (resourceKey(key) === e.path) current.delete(key);
        continue;
      }
      const previous = current.get(e.path);
      if (previous !== undefined) assert.equal(e.respHash, previous);
      current.set(e.path, e.respHash!);
    }
  });

  it("데이터 변경 주기: respHash가 평균 changeIntervalSec마다 바뀐다", () => {
    // cold: 리소스 5개 × 3600초 / 100초 = 변경 약 180번. 요청이 훨씬 잦아 거의 모두 관찰된다
    const last = new Map<number, string>();
    let changes = 0;
    for (const e of all.filter((e) => e.endpoint === "cold")) {
      const previous = last.get(e.resourceId);
      if (previous !== undefined && previous !== e.respHash) changes++;
      last.set(e.resourceId, e.respHash!);
    }
    near(changes, 180, 40, "변경 횟수");
  });

  it("같은 respHash면 size도 같다", () => {
    const sizes = new Map<string, number>();
    for (const e of all) {
      if (e.respHash === null) continue;
      assert.equal(sizes.get(e.respHash) ?? e.size, e.size);
      sizes.set(e.respHash, e.size);
    }
  });
});

describe("설정 검증", () => {
  const broken: [string, (c: any) => void][] = [
    ["알 수 없는 키(오타)", (c) => (c.endpoints[0].writeRate = 0.1)],
    ["writeRatio 범위", (c) => (c.endpoints[0].writeRatio = 1.5)],
    ["GET 쓰기 메서드", (c) => (c.endpoints[0].writeMethods = { GET: 1 })],
    ["공백 든 경로", (c) => (c.endpoints[0].path = "/api/a b/{id}")],
    ["{id} 없는데 리소스 여러 개", (c) => (c.endpoints[0].path = "/api/items")],
    ["시간대 없는 start", (c) => (c.start = "2026-11-23T00:00:00")],
    ["겹치는 이름", (c) => (c.endpoints[1].name = "hot")],
  ];
  for (const [label, mutate] of broken) {
    it(`${label}는 거절한다`, () => {
      const raw = structuredClone(BASE);
      mutate(raw);
      assert.throws(() => parseConfig(raw));
    });
  }
});
