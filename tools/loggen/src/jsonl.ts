import { once } from "node:events";
import type { Writable } from "node:stream";
import type { LogEvent } from "./generator.ts";

/** DESIGN 4장 JSON Lines 한 줄 (줄바꿈 제외). 필드 순서: ts, method, path, status, latencyMs, size, respHash */
export function toJsonLine(event: LogEvent): string {
  let line =
    `{"ts":"${new Date(event.tsMs).toISOString()}","method":"${event.method}","path":${JSON.stringify(event.path)},` +
    `"status":${event.status},"latencyMs":${event.latencyMs},"size":${event.size}`;
  if (event.respHash !== null) {
    line += `,"respHash":"${event.respHash}"`;
  }
  return line + "}";
}

const CHUNK_CHARS = 1 << 16;

/** 줄을 64KB씩 모아 쓰고, 스트림 버퍼가 차면 drain을 기다린다 (100만 줄이어도 메모리 일정) */
export async function writeJsonLines(events: Iterable<LogEvent>, out: Writable): Promise<{ lines: number; bytes: number }> {
  let chunk = "";
  let lines = 0;
  let bytes = 0;
  const flush = async (): Promise<void> => {
    bytes += Buffer.byteLength(chunk);
    const accepted = out.write(chunk);
    chunk = "";
    if (!accepted) {
      await once(out, "drain");
    }
  };
  for (const event of events) {
    chunk += toJsonLine(event) + "\n";
    lines++;
    if (chunk.length >= CHUNK_CHARS) {
      await flush();
    }
  }
  if (chunk !== "") {
    await flush();
  }
  return { lines, bytes };
}
