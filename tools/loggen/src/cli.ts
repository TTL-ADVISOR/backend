#!/usr/bin/env node
/**
 * 샘플 로그 생성.
 *   node src/cli.ts --scenario product-detail --out out/product-detail.jsonl
 *   node src/cli.ts --config my-config.json --requests 1000000 --seed 7 > big.jsonl
 */
import { createWriteStream, mkdirSync } from "node:fs";
import { dirname } from "node:path";
import type { Writable } from "node:stream";
import { parseArgs } from "node:util";
import { ConfigError, loadConfig, parseConfig, type LoggenConfig } from "./config.ts";
import { generateEvents } from "./generator.ts";
import { writeJsonLines } from "./jsonl.ts";
import { scenarioConfigPath } from "./scenarios.ts";

// 백엔드 업로드 한도 (application.yml max-file-size, AppProperties.Upload.maxLines)
const UPLOAD_MAX_BYTES = 100 * 1024 * 1024;
const UPLOAD_MAX_LINES = 1_000_000;

const USAGE = `사용법: node src/cli.ts (--scenario <이름> | --config <파일>) [--out <파일>] [--seed <정수>] [--requests <정수>]

  --scenario  scenarios/<이름>/config.json 사용 (product-detail, cart, categories, search)
  --config    설정 파일 경로
  --out       출력 파일 (없으면 표준 출력)
  --seed      설정의 seed 대신 쓸 값
  --requests  설정의 requests(줄 수) 대신 쓸 값`;

function resolveConfig(argv: string[]): { config: LoggenConfig; out: string | undefined } {
  const { values } = parseArgs({
    args: argv,
    options: {
      scenario: { type: "string" },
      config: { type: "string" },
      out: { type: "string" },
      seed: { type: "string" },
      requests: { type: "string" },
      help: { type: "boolean", short: "h" },
    },
  });
  if (values.help) {
    console.log(USAGE);
    process.exit(0);
  }
  if ((values.scenario === undefined) === (values.config === undefined)) {
    throw new ConfigError(`--scenario와 --config 중 하나만 주세요\n\n${USAGE}`);
  }
  const file = values.scenario !== undefined ? scenarioConfigPath(values.scenario) : values.config!;
  const config = loadConfig(file);
  // 덮어쓴 값도 같은 규칙으로 다시 검증한다
  return {
    config: parseConfig({
      ...config,
      ...(values.seed !== undefined && { seed: Number(values.seed) }),
      ...(values.requests !== undefined && { requests: Number(values.requests) }),
    }),
    out: values.out,
  };
}

async function main(): Promise<void> {
  const { config, out } = resolveConfig(process.argv.slice(2));
  const startedAt = performance.now();
  let stream: Writable;
  if (out !== undefined) {
    mkdirSync(dirname(out), { recursive: true });
    stream = createWriteStream(out);
  } else {
    stream = process.stdout;
    // `| head` 처럼 읽는 쪽이 먼저 닫혀도 오류 없이 끝낸다
    process.stdout.on("error", (error: NodeJS.ErrnoException) => {
      if (error.code === "EPIPE") {
        process.exit(0);
      }
      throw error;
    });
  }

  const { lines, bytes } = await writeJsonLines(generateEvents(config), stream);
  if (out !== undefined) {
    stream.end();
    await new Promise<void>((resolve, reject) => {
      stream.once("finish", resolve);
      stream.once("error", reject);
    });
  }

  const seconds = ((performance.now() - startedAt) / 1000).toFixed(1);
  const megabytes = (bytes / 1024 / 1024).toFixed(1);
  console.error(`${lines.toLocaleString("en-US")}줄, ${megabytes}MB${out !== undefined ? ` → ${out}` : ""} (${seconds}초, seed ${config.seed})`);
  if (bytes > UPLOAD_MAX_BYTES || lines > UPLOAD_MAX_LINES) {
    console.error("주의: 백엔드 업로드 한도(100MB, 1,000,000줄)를 넘습니다. 업로드하려면 --requests를 줄이세요.");
  }
}

main().catch((error: unknown) => {
  console.error(error instanceof ConfigError ? error.message : error);
  process.exit(1);
});
