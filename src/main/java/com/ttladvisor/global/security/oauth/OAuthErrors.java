package com.ttladvisor.global.security.oauth;

/** 실패해서 로그인 화면으로 돌려보낼 때 붙이는 코드 (docs/API.md 0-5) */
final class OAuthErrors {

    static final String EMAIL_ALREADY_REGISTERED = "EMAIL_ALREADY_REGISTERED";
    static final String EMAIL_UNVERIFIED = "OAUTH_EMAIL_UNVERIFIED";
    static final String FAILED = "OAUTH_FAILED";

    private OAuthErrors() {
    }

    static String loginPage(String code) {
        return "/login?error=" + code;
    }
}
