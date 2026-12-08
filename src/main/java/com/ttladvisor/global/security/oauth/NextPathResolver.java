package com.ttladvisor.global.security.oauth;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;

/**
 * 로그인 시작 요청을 만든다. 로그인 전에 가려던 화면({@code ?next=})을 세션에 적어 두고,
 * 켜지 않은 제공자는 처리하지 않아 404가 되게 한다.
 */
class NextPathResolver implements OAuth2AuthorizationRequestResolver {

    static final String BASE_URI = "/api/auth/oauth2/authorization";
    static final String NEXT_ATTRIBUTE = "OAUTH_NEXT";
    private static final int NEXT_MAX = 500;

    private final ClientRegistrationRepository clients;
    private final DefaultOAuth2AuthorizationRequestResolver delegate;

    NextPathResolver(ClientRegistrationRepository clients) {
        this.clients = clients;
        this.delegate = new DefaultOAuth2AuthorizationRequestResolver(clients, BASE_URI);
    }

    @Override
    public OAuth2AuthorizationRequest resolve(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        if (!path.startsWith(BASE_URI + "/")
                || clients.findByRegistrationId(path.substring(BASE_URI.length() + 1)) == null) {
            return null;
        }
        OAuth2AuthorizationRequest resolved = delegate.resolve(request);
        if (resolved != null) {
            String next = request.getParameter("next");
            if (isLocalPath(next)) {
                request.getSession().setAttribute(NEXT_ATTRIBUTE, next);
            } else {
                request.getSession().removeAttribute(NEXT_ATTRIBUTE);
            }
        }
        return resolved;
    }

    @Override
    public OAuth2AuthorizationRequest resolve(HttpServletRequest request, String clientRegistrationId) {
        return delegate.resolve(request, clientRegistrationId);
    }

    /**
     * 우리 사이트 안의 경로만 받는다 (오픈 리다이렉트 방지). 브라우저는 {@code \}를 {@code /}로 읽고
     * 탭·줄바꿈을 지우므로, 그런 글자가 있으면 {@code //다른사이트}가 될 수 있어 거절한다.
     */
    static boolean isLocalPath(String next) {
        return next != null
                && next.length() <= NEXT_MAX
                && next.startsWith("/")
                && !next.startsWith("//")
                && next.chars().allMatch(c -> c >= 0x21 && c <= 0x7e && c != '\\');
    }
}
