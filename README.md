# TTL Advisor — Backend

API 액세스 로그를 분석해 엔드포인트별 Redis TTL을 추천하는 서비스의 API 서버입니다.

- 설계: [docs/DESIGN.md](docs/DESIGN.md)
- API 명세: [docs/API.md](docs/API.md)
- 로드맵: [docs/ROADMAP.md](docs/ROADMAP.md)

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

## 테스트

```bash
./gradlew test   # Testcontainers가 MySQL 컨테이너를 띄우므로 Docker 실행 필요
```
