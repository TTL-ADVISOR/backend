# loggen — 샘플 API 액세스 로그 생성기

[DESIGN.md 4장](../../docs/DESIGN.md#4-입력-로그-포맷-json-lines)의 JSON Lines 로그를 만든다.
같은 설정과 시드면 출력이 바이트 단위로 같고, 줄 단위로 스트리밍해 쓰므로 100만 줄도 메모리가 거의 늘지 않는다.

## 설치와 실행

Node 22.18 이상 (TypeScript를 빌드 없이 실행한다).

```bash
cd tools/loggen
npm install
```

```bash
npm run gen -- --scenario product-detail --out out/product-detail.jsonl
```

| 명령 | 설명 |
|---|---|
| `npm run gen -- --scenario <이름> \| --config <파일> [--out <파일>] [--seed N] [--requests N]` | 로그 생성 (`--out`이 없으면 표준 출력) |
| `npm run check -- <파일>...` | 파일이 파서 검증 규칙을 지키는지 확인 |
| `npm run calibrate -- [--scenario <이름>] [--seeds N] [--curve]` | 시나리오가 정답 파일과 맞는지 참고 분석기로 확인 |
| `npm test` / `npm run typecheck` | 테스트 / 타입 검사 |

백엔드 업로드 한도는 100MB, 100만 줄이다. 한 줄이 약 140바이트라 100만 줄은 100MB를 넘으니 업로드용은 약 70만 줄 이하로 만든다 (넘으면 경고).

## 설정 파일

[scenarios/](scenarios) 의 `config.json`이 예시다. 알 수 없는 키는 오류다.

| 키 | 설명 |
|---|---|
| `seed` | 0~4294967295 |
| `start`, `durationSec`, `requests` | 시작 시각, 기간(초), 줄 수 |
| `endpoints[].weight` | 요청 비중(상대값) |
| `endpoints[].path` | `{id}`가 리소스 번호. 예: `/api/products/{id}` |
| `endpoints[].queryVariants` | 읽기에 붙일 쿼리(고르게 선택). 캐시 키만 달라지고 리소스 키는 같다 |
| `endpoints[].resources`, `zipfExponent` | 리소스 수, Zipf 지수(0 = 균등) |
| `endpoints[].writeRatio`, `writeMethods` | 쓰기 비율, 메서드 비중(POST/PUT/PATCH/DELETE) |
| `endpoints[].changeIntervalSec` | API 쓰기 없이 데이터(respHash)가 바뀌는 평균 주기. `null`이면 쓰기로만 바뀐다 |
| `endpoints[].latencyMs`, `sizeBytes` | `{"dist":"fixed","value"}`, `{"dist":"uniform","min","max"}`, `{"dist":"lognormal","median","sigma","max?"}` |

## 시나리오와 정답

| 시나리오 | 내용 | 기대 판정 | 기대 TTL(초) |
|---|---|---|---|
| `product-detail` | 자주 읽고 가끔 바뀜 (30만 줄/1일) | `CACHE` | 120~600 |
| `cart` | 사용자별, 쓰기 60% (15만 줄/1일) | `DONT_CACHE` | - |
| `categories` | 거의 안 바뀜 (4만 줄/3일) | `CACHE` | 21600 |
| `search` | 요청 60건 | `INSUFFICIENT_DATA` | - |

정답은 `scenarios/<이름>/expected.json`에 판정·TTL 범위·분석 파라미터·이유와 함께 있다.
후보 TTL은 로그 기간의 절반을 넘는 값이 빠지므로 설정의 `durationSec`를 줄이면 정답이 달라진다.

`src/reference.ts`는 DESIGN 5장(B9·B10 규칙)을 옮긴 **참고용** 분석기다. 정답 범위를 정하고 확인하는 데 쓰며 백엔드 구현을 대신하지 않는다.

## 백엔드 추천기 검증 (B9·B10 병합 후 추가 예정)

백엔드 `src/test/java`에 통합 테스트를 추가한다.

1. 시나리오 로그를 만든다: `npm run gen -- --scenario <이름> --out out/<이름>.jsonl`
2. `JsonLinesParser`로 읽고 오류 0줄인지 확인한다.
3. `PathNormalizer`로 패턴·캐시 키·리소스 키를 구한다. 키가 `expected.json`의 `method`·`pattern`과 같아야 한다.
4. 요청 순서대로 `TtlSimulator`에 넣는다. GET 2xx는 `read(...)`, POST/PUT/PATCH/DELETE는 `write(ts, resourceKey)`.
   후보는 `analysisParams.candidateTtlsSec`에서 (마지막 ts − 첫 ts)의 절반을 넘는 값을 뺀다.
5. `results()`를 `Candidate.from`으로 바꿔 `TtlRecommender.recommend(읽기 수, 쓰기 비율, maxStalenessSec, 후보, 제외 후보)`를 호출한다.
6. 판정이 `verdict`와 같고, `CACHE`면 추천 TTL이 `recommendedTtlSec.min`~`max` 안인지 확인한다.

시드를 바꿔(`--seed`) 반복하면 우연에 기대지 않는지 볼 수 있다.
