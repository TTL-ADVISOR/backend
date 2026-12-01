-- B8: 정책 패턴을 대소문자·악센트까지 구분해 비교한다.
-- 기본 정렬(utf8mb4_0900_ai_ci)에서는 '/Users/:id'와 '/users/:id', '/café/:id'와 '/cafe/:id'가
-- 같은 값으로 취급되어 UNIQUE (project_id, method, pattern)에 막혔다. 경로는 대소문자를 구분하고,
-- PathNormalizer와 정책 API의 중복 검사도 글자 그대로 비교하므로 DB도 같은 기준(이진 비교)으로 맞춘다.
ALTER TABLE endpoint_policy
    MODIFY pattern VARCHAR(255) CHARACTER SET utf8mb4 COLLATE utf8mb4_bin NOT NULL COMMENT '경로 패턴 (대소문자 구분)';
