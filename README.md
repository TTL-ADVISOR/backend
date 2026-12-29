# TTL Advisor — Backend

API 액세스 로그를 분석해 엔드포인트별 Redis TTL을 추천하는 서비스의 API 서버입니다.

- 설계: [docs/DESIGN.md](docs/DESIGN.md)
- API 명세: [docs/API.md](docs/API.md)
- 로드맵: [docs/ROADMAP.md](docs/ROADMAP.md)
- 데모 시나리오: [docs/DEMO.md](docs/DEMO.md)

## 빠른 시작

```bash
docker compose up -d --build --wait   # http://localhost:8081
```

회원가입 후 프로젝트를 만들고 로그를 올리면 엔드포인트별 TTL 추천을 볼 수 있습니다. 샘플 로그와 순서는 [데모 시나리오](docs/DEMO.md)를 참고하세요. 프론트 저장소(`../frontend`, `dev` 브랜치)가 필요합니다.

## Stack

Java 21 · Spring Boot 4.1 · Gradle 9 · MySQL 8.4 · Flyway · Testcontainers · Docker

## 로컬 실행

필요: JDK 21, Docker

```bash
docker compose up -d --wait mysql   # MySQL 8.4 (localhost:3306, ttl/ttl)
./gradlew bootRun                   # http://localhost:8080
```

DB 접속 정보는 환경 변수 `DB_HOST`, `DB_PORT`, `DB_NAME`, `DB_USERNAME`, `DB_PASSWORD`로 바꿀 수 있습니다.

## 전체 실행 (Docker)

MySQL, 백엔드, 프론트를 한 번에 띄웁니다. 프론트 저장소를 이 저장소와 나란히 두고 `dev` 브랜치를 받아 둡니다.

```
TTL개인프로젝트/
  backend/    ← 여기서 실행
  frontend/
```

```bash
docker compose up -d --build --wait
```

http://localhost:8081 에서 열립니다. 백엔드는 밖으로 열지 않고 프론트의 nginx를 거쳐서만 접근합니다.

| 환경 변수 | 기본값 | 설명 |
|---|---|---|
| `WEB_PORT` | `8081` | 브라우저로 접속하는 포트 |
| `MYSQL_PORT` | `3306` | 내 컴퓨터에서 MySQL에 붙는 포트 |
| `FRONTEND_CONTEXT` | `../frontend` | 프론트 저장소 위치 |

```bash
docker compose down      # 멈춤 (데이터 유지)
docker compose down -v   # 멈춤 + DB 데이터 삭제
```

## 소셜 로그인 (선택)

Google·GitHub 콘솔에서 OAuth 앱을 만들고, 콜백(리다이렉트) 주소를 등록합니다.

| 실행 방법 | 콜백 주소 |
|---|---|
| 개발 서버 | `http://localhost:5173/api/auth/oauth2/callback/google` (`github`도 같은 꼴) |
| 전체 실행 (Docker) | `http://localhost:8081/api/auth/oauth2/callback/google` |

발급받은 값을 환경 변수 `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET`, `GITHUB_CLIENT_ID`, `GITHUB_CLIENT_SECRET`으로 넣습니다.
Docker로 띄울 때는 이 폴더의 `.env` 파일에 적어도 됩니다(`.env`는 커밋되지 않습니다). 값이 없는 제공자는 버튼이 보이지 않습니다.

## AI 설명 (선택)

엔드포인트 상세에서 추천 결과를 쉬운 글로 풀어 줍니다. [Google AI Studio](https://aistudio.google.com/apikey)에서 키를 만들어 환경 변수로 넣습니다. 키가 없으면 화면에 보이지 않습니다.

| 환경 변수 | 기본값 | 설명 |
|---|---|---|
| `GEMINI_API_KEY` | 없음 | Gemini API 키 |
| `GEMINI_MODEL` | `gemini-3.8-flash` | 사용할 모델 |
| `AI_DAILY_LIMIT_PER_USER` | `20` | 한 사람이 24시간에 새로 만들 수 있는 설명 수 |

Docker로 띄울 때는 이 폴더의 `.env` 파일에 적어도 됩니다. 원본 로그는 보내지 않고 경로 패턴과 집계 값만 보냅니다. 무료 등급은 보낸 내용이 Google 제품 개선에 쓰일 수 있습니다.

## 샘플 로그

[tools/loggen](tools/loggen/README.md)이 분석 결과를 검증할 수 있는 샘플 로그를 만듭니다.

```bash
cd tools/loggen && npm install
npm run gen -- --scenario product-detail --out out/product-detail.jsonl
```

## 테스트

```bash
./gradlew test   # Testcontainers가 MySQL 컨테이너를 띄우므로 Docker 실행 필요
```
