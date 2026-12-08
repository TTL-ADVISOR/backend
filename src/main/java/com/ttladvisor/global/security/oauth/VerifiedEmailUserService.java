package com.ttladvisor.global.security.oauth;

import com.ttladvisor.config.AppProperties;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.security.oauth2.client.userinfo.DefaultOAuth2UserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserRequest;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.user.DefaultOAuth2User;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * GitHub 사용자 정보에 인증된 기본 이메일을 붙인다. {@code /user}의 email은 공개용 값이라 믿지 않고,
 * {@code /user/emails}에서 인증된 기본 이메일만 받는다.
 */
@Component
class VerifiedEmailUserService implements OAuth2UserService<OAuth2UserRequest, OAuth2User> {

    static final String VERIFIED_EMAIL = "verified_email";
    private static final String GITHUB_EMAILS = "https://api.github.com/user/emails";

    private final DefaultOAuth2UserService delegate = new DefaultOAuth2UserService();
    private final RestClient restClient;
    private final String emailsUri;

    VerifiedEmailUserService(AppProperties properties) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(5));
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.restClient = RestClient.builder().requestFactory(factory).build();
        String configured = properties.oauth().github().emailsUri();
        this.emailsUri = configured != null ? configured : GITHUB_EMAILS;
    }

    @Override
    public OAuth2User loadUser(OAuth2UserRequest request) {
        OAuth2User user = delegate.loadUser(request);
        Map<String, Object> attributes = new HashMap<>(user.getAttributes());
        attributes.put(VERIFIED_EMAIL, primaryVerifiedEmail(request));
        String nameKey = request.getClientRegistration().getProviderDetails().getUserInfoEndpoint()
                .getUserNameAttributeName();
        return new DefaultOAuth2User(user.getAuthorities(), attributes, nameKey);
    }

    private String primaryVerifiedEmail(OAuth2UserRequest request) {
        List<Map<String, Object>> emails;
        try {
            emails = restClient.get()
                    .uri(emailsUri)
                    .headers(headers -> headers.setBearerAuth(request.getAccessToken().getTokenValue()))
                    .retrieve()
                    .body(new ParameterizedTypeReference<>() {
                    });
        } catch (RestClientException e) {
            throw new OAuth2AuthenticationException(new OAuth2Error(OAuthErrors.FAILED), e);
        }
        return (emails == null ? List.<Map<String, Object>>of() : emails).stream()
                .filter(e -> Boolean.TRUE.equals(e.get("primary")) && Boolean.TRUE.equals(e.get("verified")))
                .map(e -> e.get("email"))
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .findFirst()
                .orElseThrow(() -> new OAuth2AuthenticationException(new OAuth2Error(OAuthErrors.EMAIL_UNVERIFIED)));
    }
}
