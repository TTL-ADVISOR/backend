import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { calibrateScenario } from "../src/calibrate.ts";
import { loadConfig } from "../src/config.ts";
import { replayConfig } from "../src/reference.ts";
import { loadExpected, scenarioConfigPath, scenarioNames } from "../src/scenarios.ts";

describe("시나리오와 정답 파일", () => {
  it("네 시나리오가 있다", () => {
    assert.deepEqual(scenarioNames(), ["cart", "categories", "product-detail", "search"]);
  });

  for (const name of scenarioNames()) {
    it(`${name}: 정답 파일 형식이 설정과 맞고, 참고 분석기 결과가 정답 안에 있다`, () => {
      const expected = loadExpected(name);
      const names = loadConfig(scenarioConfigPath(name)).endpoints.map((e) => e.name);
      assert.equal(expected.scenario, name);
      assert.deepEqual(expected.endpoints.map((e) => e.endpoint), names);
      for (const endpoint of expected.endpoints) {
        assert.equal(endpoint.recommendedTtlSec !== null, endpoint.verdict === "CACHE");
      }
      assert.deepEqual(calibrateScenario(name, 1).flatMap((r) => r.mismatches), []);
    });
  }
});

describe("참고 분석기 재생 규칙 (B9와 같음)", () => {
  it("쓰기는 같은 리소스를 무효화하고, 쓰기가 많으면 히트율이 낮아진다", () => {
    const base = loadConfig(scenarioConfigPath("product-detail"));
    const run = (writeRatio: number) =>
      replayConfig({ ...base, requests: 20_000, endpoints: [{ ...base.endpoints[0], writeRatio }] }).finish()[0];
    assert.ok(run(0.5).points.at(-1)!.hitRate < run(0).points.at(-1)!.hitRate);
  });
});
