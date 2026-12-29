package com.ttladvisor.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * application.yml의 {@code app.*} 설정.
 */
@ConfigurationProperties("app")
public record AppProperties(@DefaultValue Cors cors, @DefaultValue Async async, @DefaultValue Upload upload,
                            @DefaultValue Analysis analysis, @DefaultValue OAuth oauth,
                            @DefaultValue Ai ai) {

    /** @param allowedOrigins 프론트 개발 서버 등 허용할 Origin 목록 */
    public record Cors(@DefaultValue("http://localhost:5173") List<String> allowedOrigins) {
    }

    /**
     * 업로드 파싱·분석용 작업 스레드풀.
     *
     * @param corePoolSize  기본 스레드 수
     * @param maxPoolSize   큐가 찼을 때 늘릴 최대 스레드 수
     * @param queueCapacity 대기 작업 수. 넘치면 요청을 503으로 거절한다
     */
    /**
     * 로그 업로드 처리.
     *
     * @param maxLines           업로드 한 번에 허용하는 줄 수. 넘으면 FAILED
     * @param insertBatchSize    request_log 배치 insert 크기
     * @param progressEveryLines 이 줄 수마다 processed_lines를 갱신한다 (진행률)
     */
    public record Upload(@DefaultValue("1000000") int maxLines,
                         @DefaultValue("1000") int insertBatchSize,
                         @DefaultValue("10000") int progressEveryLines) {
    }

    /**
     * TTL 분석.
     *
     * @param pageSize    request_log를 한 번에 읽는 행 수
     * @param maxPatterns 분석 한 번에 허용하는 경로 패턴 수. 넘으면 FAILED
     */
    public record Analysis(@DefaultValue("10000") int pageSize, @DefaultValue("1000") int maxPatterns) {
    }

    /** 소셜 로그인. 클라이언트 ID·시크릿이 모두 있는 제공자만 켜진다 */
    public record OAuth(@DefaultValue OAuthClient google, @DefaultValue OAuthClient github) {
    }

    /**
     * 제공자 하나의 설정. 주소들은 비워 두면 제공자의 공식 주소를 쓴다 (테스트에서만 바꾼다).
     *
     * @param emailsUri GitHub의 이메일 목록 API ({@code /user/emails})
     */
    public record OAuthClient(String clientId, String clientSecret, String authorizationUri, String tokenUri,
                              String userInfoUri, String emailsUri) {

        public boolean enabled() {
            return clientId != null && !clientId.isBlank() && clientSecret != null && !clientSecret.isBlank();
        }
    }

    /**
     * 분석 결과의 AI 설명.
     *
     * @param dailyLimitPerUser 사용자 한 명이 24시간 동안 새로 만들 수 있는 설명 수
     */
    public record Ai(@DefaultValue("20") int dailyLimitPerUser, @DefaultValue Gemini gemini) {
    }

    /**
     * Google Gemini. 키가 없으면 AI 설명 기능이 꺼진다.
     *
     * @param baseUrl 테스트에서만 바꾼다
     * @param timeout 두 번까지 부르므로 nginx의 기본 대기 시간(60초)의 절반보다 짧게 둔다
     */
    public record Gemini(String apiKey, @DefaultValue("gemini-3.8-flash") String model,
                         @DefaultValue("https://generativelanguage.googleapis.com") String baseUrl,
                         @DefaultValue("25s") Duration timeout) {

        public boolean enabled() {
            return apiKey != null && !apiKey.isBlank();
        }

        /** 로그에 키가 찍히지 않게 한다 */
        @Override
        public String toString() {
            return "Gemini[model=" + model + ", enabled=" + enabled() + "]";
        }
    }

    public record Async(@DefaultValue("2") int corePoolSize,
                        @DefaultValue("4") int maxPoolSize,
                        @DefaultValue("50") int queueCapacity) {
    }
}
