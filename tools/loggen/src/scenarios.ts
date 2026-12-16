import { existsSync, readdirSync, readFileSync } from "node:fs";
import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";
import { ConfigError } from "./config.ts";

export const SCENARIOS_DIR = join(dirname(fileURLToPath(import.meta.url)), "..", "scenarios");

export type Verdict = "CACHE" | "DONT_CACHE" | "INSUFFICIENT_DATA";

/** 시나리오 정답 파일 (scenarios/<이름>/expected.json) */
export interface ExpectedResult {
  scenario: string;
  summary: string;
  /** 분석에 쓸 파라미터 (API.md 4-1 기본값). 추천기 검증 때 이 값으로 분석한다 */
  analysisParams: {
    candidateTtlsSec: number[];
    maxStalenessSec: number | null;
    maxStaleRate: number;
    kneeRatio: number;
    minRequestCount: number;
    minHitRate: number;
  };
  endpoints: ExpectedEndpoint[];
}

export interface ExpectedEndpoint {
  /** 생성기 설정의 엔드포인트 이름 */
  endpoint: string;
  method: string;
  /** PathNormalizer(B5)를 거친 패턴 */
  pattern: string;
  verdict: Verdict;
  /** verdict가 CACHE일 때 추천 TTL이 들어와야 하는 범위 (양 끝 포함). 아니면 null */
  recommendedTtlSec: { min: number; max: number } | null;
  /** 이 정답이 나오는 이유 (생성 조건 → 판정) */
  reason: string;
}

export function scenarioNames(): string[] {
  return readdirSync(SCENARIOS_DIR, { withFileTypes: true })
    .filter((entry) => entry.isDirectory() && existsSync(join(SCENARIOS_DIR, entry.name, "config.json")))
    .map((entry) => entry.name)
    .sort();
}

export function scenarioConfigPath(name: string): string {
  const file = join(SCENARIOS_DIR, name, "config.json");
  if (!/^[a-z0-9-]+$/.test(name) || !existsSync(file)) {
    throw new ConfigError(`시나리오가 없습니다: ${name} (있는 것: ${scenarioNames().join(", ")})`);
  }
  return file;
}

export function loadExpected(name: string): ExpectedResult {
  return JSON.parse(readFileSync(join(SCENARIOS_DIR, name, "expected.json"), "utf8")) as ExpectedResult;
}
