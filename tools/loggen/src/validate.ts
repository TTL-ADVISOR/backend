/**
 * DESIGN 4장 "파서 입력 검증 규칙"을 한 줄 단위로 확인한다.
 * 백엔드 JsonLinesParser(B6)와 같은 판정을 내도록 맞췄다 — 생성기 출력이 업로드에서 실패하지 않는지 보는 용도.
 *
 * JSON.parse는 중복 키를 조용히 덮어쓰고 200.0과 200을 구분하지 못해서, 작은 엄격 JSON 파서를 따로 둔다.
 */

const MAX_METHOD_LENGTH = 10;
const MAX_PATH_LENGTH = 500;
const MAX_HASH_LENGTH = 64;
const MAX_INT32 = 2147483647n;
const HTTP_METHOD = /^[A-Za-z0-9!#$%&'*+.^_`|~-]{1,10}$/;
const MIN_TS_MS = Date.UTC(1000, 0, 1);
const END_TS_MS = Date.UTC(9999, 11, 31, 23, 59, 59, 999) + 1;
// java.time ISO_OFFSET_DATE_TIME: 초와 소수점은 생략 가능, 소수는 9자리까지, 오프셋은 Z 또는 ±HH:MM[:SS]
const OFFSET_DATE_TIME =
  /^([+-]\d{4,9}|\d{4})-(\d{2})-(\d{2})[Tt](\d{2}):(\d{2})(?::(\d{2})(?:\.(\d{1,9}))?)?(?:([Zz])|([+-])(\d{2}):(\d{2})(?::(\d{2}))?)$/;

// Java Character.isWhitespace(c) || Character.isSpaceChar(c)
export const JAVA_SPACE = /[\t\n\u000B\f\r\u001C-\u001F\p{Z}]/u;

export const UTF8_BOM = "\uFEFF";

/** 문제가 없으면 null, 있으면 사유 */
export function validateLine(line: string): string | null {
  let root: JsonValue;
  try {
    root = new StrictJsonParser(line).parseDocument();
  } catch {
    return "JSON 파싱 실패";
  }
  if (!(root instanceof Map)) {
    return "JSON 객체가 필요합니다";
  }

  const ts = requiredText(root, "ts");
  if (typeof ts !== "string") return ts.reason;
  const tsProblem = checkTimestamp(ts);
  if (tsProblem !== null) return tsProblem;

  const method = requiredText(root, "method");
  if (typeof method !== "string") return method.reason;
  const path = requiredText(root, "path");
  if (typeof path !== "string") return path.reason;
  if (!HTTP_METHOD.test(method)) {
    return `method는 ${MAX_METHOD_LENGTH}자 이하의 HTTP 메서드여야 합니다`;
  }
  if (!path.startsWith("/") || path.includes("#") || !isStorableText(path, MAX_PATH_LENGTH) || JAVA_SPACE.test(path)) {
    return `path는 /로 시작하고 공백이나 프래그먼트가 없는 ${MAX_PATH_LENGTH}자 이하의 경로여야 합니다`;
  }

  const status = checkedInt(root.get("status"), "status", 100n, 599n);
  if (status !== null) return status;
  for (const field of ["latencyMs", "size"]) {
    const value = root.get(field);
    if (value !== undefined && value !== null) {
      const problem = checkedInt(value, field, 0n, MAX_INT32);
      if (problem !== null) return problem;
    }
  }
  const hash = root.get("respHash");
  if (hash !== undefined && hash !== null) {
    const text = requiredText(root, "respHash");
    if (typeof text !== "string") return text.reason;
    if (!isStorableText(text, MAX_HASH_LENGTH)) {
      return `respHash는 제어 문자가 없는 ${MAX_HASH_LENGTH}자 이하의 문자열이어야 합니다`;
    }
  }
  return null;
}

function requiredText(node: Map<string, JsonValue>, field: string): string | { reason: string } {
  const value = node.get(field);
  if (value === undefined || value === null) {
    return { reason: `${field} 필드 누락` };
  }
  if (typeof value !== "string" || isJavaBlank(value)) {
    return { reason: `${field} 필드는 비어 있지 않은 문자열이어야 합니다` };
  }
  return value;
}

function checkedInt(value: JsonValue | undefined, field: string, min: bigint, max: bigint): string | null {
  if (value === undefined || value === null) {
    return `${field} 필드 누락`;
  }
  // Jackson isIntegralNumber: 소수점·지수 없는 정수 표기만, canConvertToInt: 32비트 범위
  if (!(value instanceof JsonNumber) || !/^-?\d+$/.test(value.raw)) {
    return `${field}는 정수여야 합니다`;
  }
  const number = BigInt(value.raw);
  if (number < -MAX_INT32 - 1n || number > MAX_INT32) {
    return `${field}는 정수여야 합니다`;
  }
  if (number < min || number > max) {
    return `${field}는 ${min}~${max} 범위여야 합니다`;
  }
  return null;
}

function checkTimestamp(text: string): string | null {
  const match = OFFSET_DATE_TIME.exec(text);
  const formatError = "ts는 시간대가 포함된 ISO-8601 시각이어야 합니다";
  if (match === null) {
    return formatError;
  }
  const [, yearText, month, day, hour, minute, second = "0", fraction = "", zulu, sign, offsetHour, offsetMinute, offsetSecond = "0"] = match;
  const year = Number(yearText);
  if (/^\+\d{4}$/.test(yearText)) {
    return formatError; // 4자리 연도에는 부호를 붙이지 않는다
  }
  const numbers = { month: Number(month), day: Number(day), hour: Number(hour), minute: Number(minute), second: Number(second) };
  if (numbers.month < 1 || numbers.month > 12 || numbers.day < 1 || numbers.day > daysInMonth(year, numbers.month)
      || numbers.hour > 23 || numbers.minute > 59 || numbers.second > 59) {
    return formatError;
  }
  let offsetSeconds = 0;
  if (zulu === undefined) {
    const [h, m, s] = [Number(offsetHour), Number(offsetMinute), Number(offsetSecond)];
    if (h > 18 || m > 59 || s > 59 || (h === 18 && (m > 0 || s > 0))) {
      return formatError;
    }
    offsetSeconds = (sign === "-" ? -1 : 1) * (h * 3600 + m * 60 + s);
  }
  const rangeError = "ts는 UTC 1000~9999년 범위의 밀리초 단위여야 합니다";
  if (/[1-9]/.test(fraction.slice(3))) {
    return rangeError;
  }
  const date = new Date(0);
  date.setUTCFullYear(year, numbers.month - 1, numbers.day);
  date.setUTCHours(numbers.hour, numbers.minute, numbers.second, Number(fraction.slice(0, 3).padEnd(3, "0")));
  const utcMs = date.getTime() - offsetSeconds * 1000;
  if (Number.isNaN(utcMs) || utcMs < MIN_TS_MS || utcMs >= END_TS_MS) {
    return rangeError;
  }
  return null;
}

function daysInMonth(year: number, month: number): number {
  const leap = (year % 4 === 0 && year % 100 !== 0) || year % 400 === 0;
  return [31, leap ? 29 : 28, 31, 30, 31, 30, 31, 31, 30, 31, 30, 31][month - 1];
}

/** utf8mb4 컬럼 기준: 코드 포인트 수 한도, 제어 문자(Java isISOControl)와 짝 없는 서로게이트 금지 */
function isStorableText(text: string, limit: number): boolean {
  return [...text].length <= limit && !/[\p{Cc}\p{Cs}]/u.test(text);
}

/** Java String.isBlank — Character.isWhitespace만 공백으로 본다 (줄바꿈 없는 공백 U+00A0 등은 공백이 아님) */
function isJavaBlank(text: string): boolean {
  return /^[\t\n\u000B\f\r\u001C-\u001F\p{Zl}\p{Zp}\p{Zs}]*$/u.test(text) && !/[\u00A0\u2007\u202F]/.test(text);
}

export class JsonNumber {
  readonly raw: string;
  constructor(raw: string) {
    this.raw = raw;
  }
}

export type JsonValue = null | boolean | string | JsonNumber | JsonValue[] | Map<string, JsonValue>;

const STRING = /"(?:[^"\\\u0000-\u001F]|\\(?:["\\/bfnrt]|u[0-9a-fA-F]{4}))*"/y;
const NUMBER = /-?(?:0|[1-9]\d*)(?:\.\d+)?(?:[eE][+-]?\d+)?/y;

/** RFC 8259 JSON. 중복 키(모든 깊이)와 뒤에 남는 값을 오류로 본다 (Jackson STRICT_DUPLICATE_DETECTION, FAIL_ON_TRAILING_TOKENS) */
export class StrictJsonParser {
  private readonly text: string;
  private pos = 0;

  constructor(text: string) {
    this.text = text;
  }

  parseDocument(): JsonValue {
    this.skipWhitespace();
    const value = this.value();
    this.skipWhitespace();
    if (this.pos !== this.text.length) {
      throw new SyntaxError(`값 뒤에 다른 내용이 있습니다 (위치 ${this.pos})`);
    }
    return value;
  }

  private value(): JsonValue {
    const ch = this.text[this.pos];
    if (ch === "{") return this.object();
    if (ch === "[") return this.array();
    if (ch === '"') return this.string();
    if (ch === "-" || (ch >= "0" && ch <= "9")) return this.number();
    for (const [literal, value] of [["true", true], ["false", false], ["null", null]] as const) {
      if (this.text.startsWith(literal, this.pos)) {
        this.pos += literal.length;
        return value;
      }
    }
    throw new SyntaxError(`알 수 없는 값 (위치 ${this.pos})`);
  }

  private object(): Map<string, JsonValue> {
    const map = new Map<string, JsonValue>();
    this.pos++;
    this.skipWhitespace();
    if (this.text[this.pos] === "}") {
      this.pos++;
      return map;
    }
    for (;;) {
      this.skipWhitespace();
      if (this.text[this.pos] !== '"') throw new SyntaxError(`키가 필요합니다 (위치 ${this.pos})`);
      const key = this.string();
      if (map.has(key)) throw new SyntaxError(`중복 키 ${key}`);
      this.skipWhitespace();
      this.expect(":");
      this.skipWhitespace();
      map.set(key, this.value());
      this.skipWhitespace();
      if (this.text[this.pos] === ",") {
        this.pos++;
        continue;
      }
      this.expect("}");
      return map;
    }
  }

  private array(): JsonValue[] {
    const items: JsonValue[] = [];
    this.pos++;
    this.skipWhitespace();
    if (this.text[this.pos] === "]") {
      this.pos++;
      return items;
    }
    for (;;) {
      this.skipWhitespace();
      items.push(this.value());
      this.skipWhitespace();
      if (this.text[this.pos] === ",") {
        this.pos++;
        continue;
      }
      this.expect("]");
      return items;
    }
  }

  private string(): string {
    STRING.lastIndex = this.pos;
    const match = STRING.exec(this.text);
    if (match === null) throw new SyntaxError(`문자열 형식 오류 (위치 ${this.pos})`);
    this.pos += match[0].length;
    return JSON.parse(match[0]) as string;
  }

  private number(): JsonNumber {
    NUMBER.lastIndex = this.pos;
    const match = NUMBER.exec(this.text);
    if (match === null) throw new SyntaxError(`숫자 형식 오류 (위치 ${this.pos})`);
    this.pos += match[0].length;
    return new JsonNumber(match[0]);
  }

  private expect(ch: string): void {
    if (this.text[this.pos] !== ch) throw new SyntaxError(`${ch}가 필요합니다 (위치 ${this.pos})`);
    this.pos++;
  }

  private skipWhitespace(): void {
    while (this.pos < this.text.length && " \t\n\r".includes(this.text[this.pos])) {
      this.pos++;
    }
  }
}
