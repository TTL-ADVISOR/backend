#!/usr/bin/env node
/**
 * 시나리오를 시드 여러 개로 만들어 참고용 분석기(reference.ts)로 돌리고, 정답 파일과 맞는지 본다.
 *   node src/calibrate.ts                         모든 시나리오, 시드 5개
 *   node src/calibrate.ts --scenario cart --seeds 20 --curve
 */
import { pathToFileURL } from "node:url";
import { parseArgs } from "node:util";
import { loadConfig } from "./config.ts";
import { replayConfig, type EndpointAnalysis } from "./reference.ts";
import { loadExpected, scenarioConfigPath, scenarioNames, type ExpectedEndpoint } from "./scenarios.ts";

export interface EndpointCalibration {
  expected: ExpectedEndpoint;
  /** 시드별 결과 */
  runs: { seed: number; analysis: EndpointAnalysis }[];
  mismatches: string[];
}

/** 시나리오 설정의 seed부터 seeds개 시드로 돌려 정답과 비교한다 */
export function calibrateScenario(name: string, seeds: number): EndpointCalibration[] {
  const config = loadConfig(scenarioConfigPath(name));
  const expected = loadExpected(name);
  const results = expected.endpoints.map((endpoint) => ({ expected: endpoint, runs: [], mismatches: [] }) as EndpointCalibration);
  for (let i = 0; i < seeds; i++) {
    const seed = (config.seed + i) >>> 0;
    const analyzer = replayConfig({ ...config, seed }, expected.analysisParams);
    const analyses = analyzer.finish();
    for (const result of results) {
      const analysis = analyses.find((a) => a.endpoint === result.expected.endpoint);
      if (analysis === undefined) {
        result.mismatches.push(`시드 ${seed}: ${result.expected.endpoint} 요청이 하나도 없습니다`);
        continue;
      }
      result.runs.push({ seed, analysis });
      const problem = compare(result.expected, analysis);
      if (problem !== null) {
        result.mismatches.push(`시드 ${seed}: ${problem}`);
      }
    }
  }
  return results;
}

function compare(expected: ExpectedEndpoint, actual: EndpointAnalysis): string | null {
  if (actual.verdict !== expected.verdict) {
    return `판정 ${actual.verdict} (정답 ${expected.verdict})`;
  }
  const range = expected.recommendedTtlSec;
  if (range === null) {
    return actual.recommendedTtlSec === null ? null : `추천 TTL ${actual.recommendedTtlSec}초 (정답 없음)`;
  }
  if (actual.recommendedTtlSec === null || actual.recommendedTtlSec < range.min || actual.recommendedTtlSec > range.max) {
    return `추천 TTL ${actual.recommendedTtlSec}초 (정답 ${range.min}~${range.max}초)`;
  }
  return null;
}

function percent(value: number): string {
  return `${(value * 100).toFixed(2)}%`;
}

function printCurve(analysis: EndpointAnalysis): void {
  console.log(`    요청 ${analysis.requestCount.toLocaleString("en-US")}, 쓰기 비율 ${percent(analysis.writeRatio)}, 캐시 키 ${analysis.uniqueKeys.toLocaleString("en-US")}개`
    + (analysis.excludedTtlsSec.length > 0 ? `, 기간 때문에 뺀 후보 ${analysis.excludedTtlsSec.join(",")}초` : ""));
  console.log("    TTL(초)    hitRate  staleRate");
  for (const point of analysis.points) {
    console.log(`    ${String(point.ttlSec).padStart(6)}  ${percent(point.hitRate).padStart(9)}  ${percent(point.staleRate).padStart(9)}`);
  }
}

function main(): void {
  const { values } = parseArgs({
    options: {
      scenario: { type: "string" },
      seeds: { type: "string", default: "5" },
      curve: { type: "boolean", default: false },
    },
  });
  const seeds = Number(values.seeds);
  if (!Number.isInteger(seeds) || seeds < 1) {
    throw new Error("--seeds는 1 이상의 정수여야 합니다");
  }
  const names = values.scenario !== undefined ? [values.scenario] : scenarioNames();
  let failed = false;
  for (const name of names) {
    console.log(`\n■ ${name}`);
    for (const result of calibrateScenario(name, seeds)) {
      const { expected, runs, mismatches } = result;
      const ttls = runs.map((run) => run.analysis.recommendedTtlSec).filter((ttl) => ttl !== null);
      const verdicts = [...new Set(runs.map((run) => run.analysis.verdict))].join("/");
      const ttlText = ttls.length > 0 ? ` ${Math.min(...ttls)}~${Math.max(...ttls)}초` : "";
      const expectedTtl = expected.recommendedTtlSec === null ? "" : ` ${expected.recommendedTtlSec.min}~${expected.recommendedTtlSec.max}초`;
      console.log(`  ${expected.method} ${expected.pattern}: 결과 ${verdicts}${ttlText} / 정답 ${expected.verdict}${expectedTtl}`
        + ` → ${mismatches.length === 0 ? "맞음" : "틀림"}`);
      for (const mismatch of mismatches.slice(0, 10)) {
        console.log(`    - ${mismatch}`);
      }
      if (values.curve && runs.length > 0) {
        printCurve(runs[0].analysis);
      }
      failed ||= mismatches.length > 0;
    }
  }
  console.log(`\n시드 ${seeds}개로 확인했습니다.`);
  process.exit(failed ? 1 : 0);
}

if (process.argv[1] !== undefined && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
