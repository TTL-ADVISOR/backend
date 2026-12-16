package com.ttladvisor.global.security.oauth;

import com.ttladvisor.config.AppProperties;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import org.springframework.security.config.oauth2.client.CommonOAuth2Provider;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.stereotype.Component;

/**
 * 환경 변수로 켠 소셜 로그인 제공자들. Spring Boot의 {@code spring.security.oauth2.client.*} 설정은
 * 값이 비면 시작에 실패하므로, 값이 있는 제공자만 직접 등록한다.
 */
@Component
public class OAuthClients {

    static final String CALLBACK = "{baseUrl}/api/auth/oauth2/callback/{registrationId}";

    private final List<ClientRegistration> registrations = new ArrayList<>();
    private final ClientRegistrationRepository repository;

    public OAuthClients(AppProperties properties) {
        add(CommonOAuth2Provider.GOOGLE, "google", properties.oauth().google());
        add(CommonOAuth2Provider.GITHUB, "github", properties.oauth().github());
        this.repository = registrations.isEmpty() ? null : new InMemoryClientRegistrationRepository(registrations);
    }

    /** 켠 제공자가 하나도 없으면 빈 값 */
    public Optional<ClientRegistrationRepository> repository() {
        return Optional.ofNullable(repository);
    }

    public List<String> providers() {
        return registrations.stream().map(r -> r.getRegistrationId().toLowerCase(Locale.ROOT)).toList();
    }

    private void add(CommonOAuth2Provider provider, String id, AppProperties.OAuthClient client) {
        if (!client.enabled()) {
            return;
        }
        ClientRegistration.Builder builder = provider.getBuilder(id)
                .clientId(client.clientId())
                .clientSecret(client.clientSecret())
                .redirectUri(CALLBACK);
        if (provider == CommonOAuth2Provider.GITHUB) {
            // 이메일을 비공개로 둔 계정도 인증된 이메일을 읽을 수 있어야 한다
            builder.scope("read:user", "user:email");
        }
        if (client.authorizationUri() != null) {
            builder.authorizationUri(client.authorizationUri());
        }
        if (client.tokenUri() != null) {
            builder.tokenUri(client.tokenUri());
        }
        if (client.userInfoUri() != null) {
            builder.userInfoUri(client.userInfoUri());
        }
        registrations.add(builder.build());
    }
}
