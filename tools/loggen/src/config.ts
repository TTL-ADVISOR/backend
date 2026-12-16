import { readFileSync } from "node:fs";
import { MAX_INT32, type Distribution } from "./random.ts";
import { JAVA_SPACE } from "./validate.ts";

/** 설정 파일 하나가 로그 전체를 정한다. 같은 설정 + 같은 시드 → 같은 출력. */
export interface LoggenConfig {
  description?: string;
  /** 0 ~ 4294967295 정수 */
  seed: number;
  /** 로그 시작 시각 (ISO-8601, 예: 2026-11-23T00:00:00.000Z) */
  start: string;
  /** 로그 기간(초). 요청 시각은 [start, start + durationSec) 안에 고르게 흩어진다 */
  durationSec: number;
  /** 출력 줄 수 (정확히 이만큼 만든다) */
  requests: number;
  endpoints: EndpointConfig[];
}

export interface EndpointConfig {
  /** 엔드포인트 이름. 해시 입력과 보정 도구 출력에만 쓰고 로그에는 나오지 않는다 */
  name: string;
  description?: string;
  /** 요청 비중 (상대값). 요청마다 이 비중으로 엔드포인트를 고른다 */
  weight: number;
  /** 읽기 경로 템플릿. {id}는 리소스 번호(1..resources). 예: /api/products/{id}, /api/search?q=kw{id} */
  path: string;
  /** 읽기 요청에 붙일 쿼리. ""는 쿼리 없음. 고르게 하나를 고른다 (캐시 키는 다르고 리소스 키는 같다) */
  queryVariants?: string[];
  /** 리소스 수 */
  resources: number;
  /** Zipf 지수. 0 = 균등, 1 ≈ 상위 리소스에 요청이 몰림. 리소스 번호 1이 가장 인기 */
  zipfExponent: number;
  /** 이 엔드포인트 요청 중 쓰기 비율 (0~1). 쓰기는 읽기 경로에서 쿼리를 뺀 같은 리소스 키로 보낸다 */
  writeRatio: number;
  /** 쓰기 메서드와 비중. 기본 {"PUT": 1} */
  writeMethods?: Record<string, number>;
  /**
   * 리소스마다 데이터(respHash)가 API 쓰기 없이 바뀌는 평균 주기(초). 간격은 지수 분포(포아송 과정)다.
   * null이면 쓰기 요청으로만 바뀐다. 쓰기 요청도 언제나 데이터를 바꾼다.
   */
  changeIntervalSec: number | null;
  /** 요청마다 뽑는 응답 시간(ms) */
  latencyMs: Distribution;
  /** 응답 크기(byte). 응답 바디(리소스·쿼리·버전)마다 하나로 정해진다 — 같은 respHash면 같은 크기 */
  sizeBytes: Distribution;
}

export const WRITE_METHODS = ["POST", "PUT", "PATCH", "DELETE"] as const;

const MAX_PATH_LENGTH = 500;
const MAX_RESOURCES = 10_000_000;
const MIN_TS_MS = Date.UTC(1000, 0, 1);
const END_TS_MS = Date.UTC(9999, 11, 31, 23, 59, 59, 999) + 1;
const ISO_INSTANT = /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(\.\d{1,3})?(Z|[+-]\d{2}:\d{2})$/;

export class ConfigError extends Error {}

export function loadConfig(file: string): LoggenConfig {
  let raw: unknown;
  try {
    raw = JSON.parse(readFileSync(file, "utf8"));
  } catch (error) {
    throw new ConfigError(`설정 파일을 읽을 수 없습니다: ${file} (${(error as Error).message})`);
  }
  return parseConfig(raw);
}

/** 알 수 없는 키도 오류로 본다 — 오타(writeRate 등)가 조용히 무시되지 않게 */
export function parseConfig(raw: unknown): LoggenConfig {
  const config = object(raw, "설정");
  allowKeys(config, "설정", ["description", "seed", "start", "durationSec", "requests", "endpoints"]);
  optionalString(config.description, "description");

  integer(config.seed, "seed", 0, 4294967295);
  if (typeof config.start !== "string" || !ISO_INSTANT.test(config.start) || Number.isNaN(Date.parse(config.start))) {
    throw new ConfigError("start는 2026-11-23T00:00:00.000Z 같은 ISO-8601 시각이어야 합니다");
  }
  positiveNumber(config.durationSec, "durationSec");
  const startMs = Date.parse(config.start);
  const endMs = startMs + Math.round((config.durationSec as number) * 1000);
  if (startMs < MIN_TS_MS || endMs > END_TS_MS) {
    throw new ConfigError("로그 기간은 UTC 1000~9999년 안에 있어야 합니다 (DESIGN 4장)");
  }
  if (Math.round((config.durationSec as number) * 1000) < 1) {
    throw new ConfigError("durationSec는 0.001초 이상이어야 합니다");
  }
  integer(config.requests, "requests", 1, Number.MAX_SAFE_INTEGER);

  if (!Array.isArray(config.endpoints) || config.endpoints.length === 0) {
    throw new ConfigError("endpoints는 비어 있지 않은 배열이어야 합니다");
  }
  const names = new Set<string>();
  config.endpoints.forEach((endpoint, index) => {
    const name = parseEndpoint(endpoint, index);
    if (names.has(name)) {
      throw new ConfigError(`엔드포인트 이름이 겹칩니다: ${name}`);
    }
    names.add(name);
  });
  return config as unknown as LoggenConfig;
}

function parseEndpoint(raw: unknown, index: number): string {
  const endpoint = object(raw, `endpoints[${index}]`);
  const at = typeof endpoint.name === "string" && endpoint.name !== "" ? endpoint.name : `endpoints[${index}]`;
  allowKeys(endpoint, at, [
    "name", "description", "weight", "path", "queryVariants", "resources", "zipfExponent",
    "writeRatio", "writeMethods", "changeIntervalSec", "latencyMs", "sizeBytes",
  ]);
  if (typeof endpoint.name !== "string" || endpoint.name.trim() === "") {
    throw new ConfigError(`${at}.name은 비어 있지 않은 문자열이어야 합니다`);
  }
  optionalString(endpoint.description, `${at}.description`);
  positiveNumber(endpoint.weight, `${at}.weight`);
  integer(endpoint.resources, `${at}.resources`, 1, MAX_RESOURCES);
  finiteNumber(endpoint.zipfExponent, `${at}.zipfExponent`, 0, 10);
  finiteNumber(endpoint.writeRatio, `${at}.writeRatio`, 0, 1);

  if (typeof endpoint.path !== "string") {
    throw new ConfigError(`${at}.path는 문자열이어야 합니다`);
  }
  const path = endpoint.path;
  if (!path.includes("{id}") && endpoint.resources !== 1) {
    throw new ConfigError(`${at}.path에 {id}가 없으면 resources는 1이어야 합니다`);
  }
  if (path.replaceAll("{id}", "").includes("{") || path.replaceAll("{id}", "").includes("}")) {
    throw new ConfigError(`${at}.path에는 {id} 말고 다른 자리표시자를 쓸 수 없습니다`);
  }

  const variants = endpoint.queryVariants ?? [""];
  if (!Array.isArray(variants) || variants.length === 0 || variants.some((v) => typeof v !== "string")) {
    throw new ConfigError(`${at}.queryVariants는 비어 있지 않은 문자열 배열이어야 합니다`);
  }
  for (const variant of variants as string[]) {
    if (variant.startsWith("?") || variant.startsWith("&")) {
      throw new ConfigError(`${at}.queryVariants에는 ?나 & 없이 "lang=en"처럼 적습니다`);
    }
  }
  // 가장 긴 경로로 DESIGN 4장 경로 규칙을 미리 확인한다
  const longestVariant = (variants as string[]).reduce((a, b) => (b.length > a.length ? b : a), "");
  const longestPath = withQuery(renderPath(path, endpoint.resources as number), longestVariant);
  const pathProblem = checkPath(longestPath);
  if (pathProblem !== null) {
    throw new ConfigError(`${at}.path: ${pathProblem} (${longestPath})`);
  }

  if (endpoint.writeMethods !== undefined) {
    const methods = object(endpoint.writeMethods, `${at}.writeMethods`);
    const entries = Object.entries(methods);
    if (entries.length === 0) {
      throw new ConfigError(`${at}.writeMethods가 비어 있습니다`);
    }
    for (const [method, weight] of entries) {
      if (!(WRITE_METHODS as readonly string[]).includes(method)) {
        throw new ConfigError(`${at}.writeMethods는 ${WRITE_METHODS.join("/")}만 쓸 수 있습니다: ${method}`);
      }
      finiteNumber(weight, `${at}.writeMethods.${method}`, 0, Number.MAX_VALUE);
    }
    if (entries.every(([, weight]) => weight === 0)) {
      throw new ConfigError(`${at}.writeMethods 비중 합이 0입니다`);
    }
  }

  if (endpoint.changeIntervalSec !== null) {
    positiveNumber(endpoint.changeIntervalSec, `${at}.changeIntervalSec (데이터가 쓰기로만 바뀌면 null)`);
  }
  distribution(endpoint.latencyMs, `${at}.latencyMs`);
  distribution(endpoint.sizeBytes, `${at}.sizeBytes`);
  return endpoint.name;
}

/** {id}를 리소스 번호로 바꾼다 */
export function renderPath(template: string, id: number): string {
  return template.replaceAll("{id}", String(id));
}

/** 쿼리 변형을 붙인다 ("" = 그대로) */
export function withQuery(path: string, variant: string): string {
  if (variant === "") {
    return path;
  }
  return path + (path.includes("?") ? "&" : "?") + variant;
}

/** 리소스 키 = 쿼리를 뺀 경로 (DESIGN 3장). 쓰기 요청은 이 경로로 보낸다 */
export function resourceKey(path: string): string {
  const query = path.indexOf("?");
  return query < 0 ? path : path.slice(0, query);
}

/** DESIGN 4장 경로 규칙. 문제가 없으면 null */
export function checkPath(path: string): string | null {
  if (!path.startsWith("/")) {
    return "/로 시작해야 합니다";
  }
  if (path.includes("#")) {
    return "프래그먼트(#)를 쓸 수 없습니다";
  }
  if ([...path].length > MAX_PATH_LENGTH) {
    return `${MAX_PATH_LENGTH}자를 넘습니다`;
  }
  if (JAVA_SPACE.test(path) || /[\p{Cc}\p{Cs}]/u.test(path)) {
    return "공백, 제어 문자, 짝 없는 서로게이트를 쓸 수 없습니다";
  }
  return null;
}

function distribution(raw: unknown, at: string): void {
  const value = object(raw, at);
  switch (value.dist) {
    case "fixed":
      allowKeys(value, at, ["dist", "value"]);
      finiteNumber(value.value, `${at}.value`, 0, MAX_INT32);
      return;
    case "uniform":
      allowKeys(value, at, ["dist", "min", "max"]);
      integer(value.min, `${at}.min`, 0, MAX_INT32);
      integer(value.max, `${at}.max`, value.min as number, MAX_INT32);
      return;
    case "lognormal":
      allowKeys(value, at, ["dist", "median", "sigma", "max"]);
      finiteNumber(value.median, `${at}.median`, Number.MIN_VALUE, MAX_INT32);
      finiteNumber(value.sigma, `${at}.sigma`, 0, 10);
      if (value.max !== undefined) {
        finiteNumber(value.max, `${at}.max`, 0, MAX_INT32);
      }
      return;
    default:
      throw new ConfigError(`${at}.dist는 fixed, uniform, lognormal 중 하나여야 합니다`);
  }
}

function object(raw: unknown, at: string): Record<string, unknown> {
  if (typeof raw !== "object" || raw === null || Array.isArray(raw)) {
    throw new ConfigError(`${at}은(는) 객체여야 합니다`);
  }
  return raw as Record<string, unknown>;
}

function allowKeys(value: Record<string, unknown>, at: string, allowed: string[]): void {
  for (const key of Object.keys(value)) {
    if (!allowed.includes(key)) {
      throw new ConfigError(`${at}: 알 수 없는 키 "${key}" (쓸 수 있는 키: ${allowed.join(", ")})`);
    }
  }
}

function optionalString(value: unknown, at: string): void {
  if (value !== undefined && typeof value !== "string") {
    throw new ConfigError(`${at}는 문자열이어야 합니다`);
  }
}

function finiteNumber(value: unknown, at: string, min: number, max: number): void {
  if (typeof value !== "number" || !Number.isFinite(value) || value < min || value > max) {
    throw new ConfigError(`${at}는 ${min} 이상 ${max} 이하의 숫자여야 합니다`);
  }
}

function positiveNumber(value: unknown, at: string): void {
  if (typeof value !== "number" || !Number.isFinite(value) || value <= 0) {
    throw new ConfigError(`${at}는 0보다 큰 숫자여야 합니다`);
  }
}

function integer(value: unknown, at: string, min: number, max: number): void {
  if (typeof value !== "number" || !Number.isInteger(value) || value < min || value > max) {
    throw new ConfigError(`${at}는 ${min} 이상 ${max} 이하의 정수여야 합니다`);
  }
}
