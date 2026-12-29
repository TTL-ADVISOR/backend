-- B19 엔드포인트 결과의 AI 설명. 결과 하나에 한 번만 만들어 다시 쓴다
CREATE TABLE endpoint_explanation (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '설명 ID',
    endpoint_result_id BIGINT       NOT NULL COMMENT '결과 ID',
    summary            TEXT         NOT NULL COMMENT '요약',
    reasoning          TEXT         NOT NULL COMMENT '판정 이유 설명',
    caution            TEXT         NOT NULL COMMENT '적용할 때 주의할 점',
    model              VARCHAR(100) NOT NULL COMMENT '설명을 만든 AI 모델',
    created_at         DATETIME(3)  NOT NULL COMMENT '생성일시',
    PRIMARY KEY (id),
    UNIQUE KEY uk_endpoint_explanation_result (endpoint_result_id),
    CONSTRAINT fk_endpoint_explanation_result FOREIGN KEY (endpoint_result_id)
        REFERENCES endpoint_result (id) ON DELETE CASCADE
) COMMENT = 'AI 설명';
