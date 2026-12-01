import assert from "node:assert/strict";
import { describe, it } from "node:test";
import { validateLine } from "../src/validate.ts";

/** 백엔드 JsonLinesParserTest와 같은 경계 */
const VALID = '{"ts":"2026-11-23T10:00:00.123Z","method":"GET","path":"/users/123?z=2&a=1","status":200}';
const swap = (from: string, to: string): string => {
  assert.ok(VALID.includes(from));
  return VALID.replace(from, to);
};

describe("validateLine (DESIGN 4장 파서 규칙)", () => {
  it("올바른 줄", () => {
    for (const line of [
      VALID,
      swap(".123Z", "+09:00"),
      swap("200}", '200,"latencyMs":null,"size":0,"respHash":"a","extra":[1]}'),
      swap("/users/123?z=2&a=1", "/" + "😀".repeat(499)),
    ]) {
      assert.equal(validateLine(line), null, line);
    }
  });

  it("틀린 줄", () => {
    for (const line of [
      "", " ", "[]", "null", VALID + " {}", VALID.slice(0, -1),
      swap("200}", '200,"status":200}'),
      swap('"ts"', '"time"'),
      swap(".123Z", ".123"),
      swap(".123Z", ".1234Z"),
      swap("2026-11-23", "2026-02-30"),
      swap("2026-11-23", "0999-11-23"),
      swap('"GET"', '"GET POST"'),
      swap('"GET"', '"ABCDEFGHIJK"'),
      swap("/users/123", "users/123"),
      swap("/users/123", "/users 123"),
      swap("/users/123", "/users#123"),
      swap("/users/123?z=2&a=1", "/" + "a".repeat(500)),
      swap("200}", '"200"}'),
      swap("200}", "200.0}"),
      swap("200}", "99}"),
      swap("200}", '200,"latencyMs":-1}'),
      swap("200}", '200,"size":2147483648}'),
      swap("200}", '200,"respHash":""}'),
      swap("200}", `200,"respHash":"${"a".repeat(65)}"}`),
    ]) {
      assert.notEqual(validateLine(line), null, JSON.stringify(line));
    }
  });
});
