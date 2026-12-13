# 데모 시나리오

샘플 로그 4개를 올려 TTL 추천이 어떻게 나오는지 보여 주는 순서입니다. 로그는 [loggen](../tools/loggen/README.md)으로 만듭니다(같은 시드면 항상 같은 파일).

## 준비

```bash
docker compose up -d --build --wait      # http://localhost:8081
cd tools/loggen && npm install           # Node 22.18 이상
for s in product-detail cart categories search; do
  npm run gen -- --scenario $s --out out/$s.jsonl
done
```

`out/`에 4개 파일이 생깁니다 (42MB, 19MB, 6MB, 9KB).

## 순서

1. http://localhost:8081 에서 회원가입합니다.
2. 프로젝트를 만듭니다 (예: "상품 API 데모").
3. 로그 파일 4개를 하나씩 업로드합니다. 상태가 `PARSED`가 되면 분석을 실행합니다.
4. 분석이 `DONE`이 되면 대시보드에서 엔드포인트 판정을 봅니다.
5. 엔드포인트를 눌러 TTL별 히트율·stale 비율 곡선을 봅니다.
6. 필요하면 추천 설정을 내보냅니다.

## 기대 결과

기본 분석 설정 기준입니다. Docker로 띄워 실제로 올린 결과이며 `tools/loggen/scenarios/*/expected.json`의 정답 범위 안입니다.

| 로그 | 줄 수 | 엔드포인트 | 판정 | 추천 TTL | 예상 히트율 | 쓰기 비율 |
|---|---|---|---|---|---|---|
| product-detail | 30만 | `GET /api/products/:id` | `CACHE` | 300초 | 71% | 1% |
| cart | 15만 | `GET /api/users/:id/cart` | `DONT_CACHE` | - | 7% | 60% |
| categories | 4만 | `GET /api/categories/:id` | `CACHE` | 21600초 (6시간) | 94% | 0.05% |
| search | 60 | `GET /api/search` | `INSUFFICIENT_DATA` | - | - | 0% |

줄 수와 요청 수가 조금 다른 것은 쓰기·실패 요청이 분석 대상(GET 2xx)에서 빠지기 때문입니다.

### 보여 줄 포인트

- **product-detail**: 자주 읽히고 가끔 바뀌어서 캐시가 이득입니다. TTL이 길수록 히트율은 오르지만 stale도 늘어, 허용 stale 1%를 넘기 전의 값을 고릅니다.
- **cart**: 사용자별 데이터인 데다 쓰기가 60%라 히트율이 낮습니다. 캐시하지 않는 쪽을 추천합니다.
- **categories**: 거의 바뀌지 않아 긴 TTL이 맞습니다. 로그가 3일이라 후보 중 가장 긴 6시간까지 쓸 수 있습니다.
- **search**: 요청이 100건 미만이라 판단하지 않습니다. 근거 없이 TTL을 내놓지 않는다는 점을 보여 줍니다.

## 정리

```bash
docker compose down -v   # 데모 데이터까지 삭제
```
