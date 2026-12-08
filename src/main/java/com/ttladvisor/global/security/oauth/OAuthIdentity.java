package com.ttladvisor.global.security.oauth;

import com.ttladvisor.user.domain.enums.OAuthProvider;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 제공자가 알려 준 사람. 인증된 이메일이 없으면 만들지 않는다.
 */
record OAuthIdentity(OAuthProvider provider, String providerUserId, String email, String name) {

    private static final int EMAIL_MAX = 255;

    static Optional<OAuthIdentity> from(String registrationId, Map<String, Object> attributes) {
        OAuthProvider provider = OAuthProvider.valueOf(registrationId.toUpperCase(Locale.ROOT));
        String id = text(attributes.get(provider == OAuthProvider.GOOGLE ? "sub" : "id"));
        String email = switch (provider) {
            case GOOGLE -> Boolean.parseBoolean(String.valueOf(attributes.get("email_verified")))
                    ? text(attributes.get("email"))
                    : null;
            case GITHUB -> text(attributes.get(VerifiedEmailUserService.VERIFIED_EMAIL));
        };
        if (id == null || email == null || email.indexOf('@') < 1 || email.length() > EMAIL_MAX) {
            return Optional.empty();
        }
        String name = text(attributes.get("name"));
        if (name == null && provider == OAuthProvider.GITHUB) {
            name = text(attributes.get("login"));
        }
        return Optional.of(new OAuthIdentity(provider, id, email, name));
    }

    private static String text(Object value) {
        String text = value == null ? "" : value.toString().strip();
        return text.isEmpty() ? null : text;
    }
}
