-- B18 소셜 로그인 계정. 한 회원은 가입에 쓴 제공자 계정을 가진다
CREATE TABLE oauth_account (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '소셜 계정 ID',
    user_id          BIGINT       NOT NULL COMMENT '회원 ID',
    provider         VARCHAR(20)  NOT NULL COMMENT '제공자(GOOGLE|GITHUB)',
    provider_user_id VARCHAR(255) COLLATE utf8mb4_bin NOT NULL COMMENT '제공자의 사용자 ID',
    created_at       DATETIME(3)  NOT NULL COMMENT '연결일시',
    PRIMARY KEY (id),
    UNIQUE KEY uk_oauth_account_provider_user (provider, provider_user_id),
    CONSTRAINT fk_oauth_account_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE
) COMMENT = '소셜 계정';
