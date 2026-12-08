package com.ttladvisor.global.security.oauth;

import com.ttladvisor.global.security.AuthUser;
import com.ttladvisor.global.security.SessionLogin;
import com.ttladvisor.user.domain.entity.User;
import com.ttladvisor.user.service.OAuthUserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

/**
 * Spring Security {@code oauth2Login}을 우리 세션 로그인에 잇는다. 성공하면 이메일 로그인과 똑같이
 * {@link AuthUser}를 세션에 담고, 실패하면 {@code /login?error=코드}로 보낸다.
 */
@Component
public class OAuthLogin {

    private static final Logger log = LoggerFactory.getLogger(OAuthLogin.class);

    private final OAuthUserService users;
    private final SessionLogin sessionLogin;
    private final SecurityContextRepository contextRepository;
    private final VerifiedEmailUserService githubUserService;

    OAuthLogin(OAuthUserService users, SessionLogin sessionLogin, SecurityContextRepository contextRepository,
               VerifiedEmailUserService githubUserService) {
        this.users = users;
        this.sessionLogin = sessionLogin;
        this.contextRepository = contextRepository;
        this.githubUserService = githubUserService;
    }

    public void configure(HttpSecurity http, ClientRegistrationRepository clients) throws Exception {
        http.oauth2Login(oauth -> oauth
                .clientRegistrationRepository(clients)
                // 로그인에만 쓰고 제공자 API를 다시 부르지 않으므로 액세스 토큰을 보관하지 않는다
                .authorizedClientRepository(new DiscardingAuthorizedClients())
                // 지정하지 않으면 Spring Security가 자체 로그인 화면을 만든다
                .loginPage("/login")
                .authorizationEndpoint(endpoint -> endpoint
                        .authorizationRequestResolver(new NextPathResolver(clients)))
                .redirectionEndpoint(endpoint -> endpoint.baseUri("/api/auth/oauth2/callback/*"))
                .userInfoEndpoint(endpoint -> endpoint.userService(githubUserService))
                .successHandler(this::onSuccess)
                .failureHandler(this::onFailure));
    }

    private void onSuccess(HttpServletRequest request, HttpServletResponse response, Authentication authentication)
            throws IOException {
        String next = takeNext(request);
        String error;
        try {
            OAuth2AuthenticationToken token = (OAuth2AuthenticationToken) authentication;
            Optional<OAuthIdentity> identity = OAuthIdentity.from(
                    token.getAuthorizedClientRegistrationId(), token.getPrincipal().getAttributes());
            if (identity.isEmpty()) {
                error = OAuthErrors.EMAIL_UNVERIFIED;
            } else {
                OAuthIdentity who = identity.get();
                Optional<User> user = users.findOrCreate(who.provider(), who.providerUserId(), who.email(), who.name());
                if (user.isPresent()) {
                    sessionLogin.login(AuthUser.of(user.get()), request, response);
                    response.sendRedirect(next != null ? next : "/");
                    return;
                }
                error = OAuthErrors.EMAIL_ALREADY_REGISTERED;
            }
        } catch (RuntimeException e) {
            log.error("소셜 로그인 처리 실패", e);
            error = OAuthErrors.FAILED;
        }
        discardProviderLogin(request, response);
        response.sendRedirect(OAuthErrors.loginPage(error));
    }

    private void onFailure(HttpServletRequest request, HttpServletResponse response, AuthenticationException exception)
            throws IOException {
        takeNext(request);
        String code = exception instanceof OAuth2AuthenticationException oauth
                && OAuthErrors.EMAIL_UNVERIFIED.equals(oauth.getError().getErrorCode())
                ? OAuthErrors.EMAIL_UNVERIFIED
                : OAuthErrors.FAILED;
        log.info("소셜 로그인 실패: {}", exception.getMessage());
        response.sendRedirect(OAuthErrors.loginPage(code));
    }

    /**
     * 성공 처리기를 부르기 전에 Spring Security가 제공자 인증 정보를 세션에 이미 저장한다.
     * 우리 회원으로 로그인시키지 못했으면 반드시 지워야 한다.
     */
    private void discardProviderLogin(HttpServletRequest request, HttpServletResponse response) {
        SecurityContextHolder.clearContext();
        contextRepository.saveContext(SecurityContextHolder.createEmptyContext(), request, response);
    }

    private static String takeNext(HttpServletRequest request) {
        HttpSession session = request.getSession(false);
        if (session == null) {
            return null;
        }
        Object next = session.getAttribute(NextPathResolver.NEXT_ATTRIBUTE);
        session.removeAttribute(NextPathResolver.NEXT_ATTRIBUTE);
        return next instanceof String path ? path : null;
    }

    private static final class DiscardingAuthorizedClients implements OAuth2AuthorizedClientRepository {

        @Override
        public <T extends OAuth2AuthorizedClient> T loadAuthorizedClient(String clientRegistrationId,
                Authentication principal, HttpServletRequest request) {
            return null;
        }

        @Override
        public void saveAuthorizedClient(OAuth2AuthorizedClient authorizedClient, Authentication principal,
                HttpServletRequest request, HttpServletResponse response) {
            // 보관하지 않는다
        }

        @Override
        public void removeAuthorizedClient(String clientRegistrationId, Authentication principal,
                HttpServletRequest request, HttpServletResponse response) {
            // 보관한 것이 없다
        }
    }
}
