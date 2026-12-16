#!/usr/bin/env node
/**
 * JSON Lines 파일이 DESIGN 4장 파서 규칙을 지키는지 본다. 하나라도 어기면 종료 코드 1.
 *   node src/check.ts out/product-detail.jsonl ../../../samples/sample-access.jsonl
 */
import { createReadStream } from "node:fs";
import { createInterface } from "node:readline";
import { UTF8_BOM, validateLine } from "./validate.ts";

const MAX_SAMPLES = 20;

async function checkFile(file: string): Promise<boolean> {
  const lines = createInterface({ input: createReadStream(file, "utf8"), crlfDelay: Number.POSITIVE_INFINITY });
  let count = 0;
  let errors = 0;
  const samples: string[] = [];
  for await (let line of lines) {
    count++;
    if (count === 1 && line.startsWith(UTF8_BOM)) {
      line = line.slice(1);
    }
    const reason = validateLine(line);
    if (reason !== null) {
      errors++;
      if (samples.length < MAX_SAMPLES) {
        samples.push(`  ${count}번째 줄: ${reason}`);
      }
    }
  }
  if (count === 0) {
    console.log(`${file}: 빈 파일 (형식 오류)`);
    return false;
  }
  console.log(`${file}: ${count.toLocaleString("en-US")}줄 중 오류 ${errors.toLocaleString("en-US")}줄`);
  samples.forEach((sample) => console.log(sample));
  return errors === 0;
}

const files = process.argv.slice(2);
if (files.length === 0) {
  console.error("사용법: node src/check.ts <파일.jsonl>...");
  process.exit(2);
}
let ok = true;
for (const file of files) {
  ok = (await checkFile(file)) && ok;
}
process.exit(ok ? 0 : 1);
