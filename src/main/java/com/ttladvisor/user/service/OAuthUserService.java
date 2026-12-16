package com.ttladvisor.user.service;

import com.ttladvisor.user.domain.entity.OAuthAccount;
import com.ttladvisor.user.domain.entity.User;
import com.ttladvisor.user.domain.enums.OAuthProvider;
import com.ttladvisor.user.repository.OAuthAccountRepository;
import com.ttladvisor.user.repository.UserRepository;
import java.time.Clock;
import java.util.Optional;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 소셜 로그인한 사람을 회원으로 바꾼다 (docs/DESIGN.md 6장 "사용자 식별과 가입").
 */
@Service
public class OAuthUserService {

    private static final int NAME_MAX = 50;

    private final UserRepository users;
    private final OAuthAccountRepository accounts;
    private final Clock clock;
    private final TransactionTemplate transaction;

    public OAuthUserService(UserRepository users, OAuthAccountRepository accounts, Clock clock,
                            PlatformTransactionManager transactionManager) {
        this.users = users;
        this.accounts = accounts;
        this.clock = clock;
        this.transaction = new TransactionTemplate(transactionManager);
    }

    /**
     * @param verifiedEmail 제공자가 인증했다고 확인한 이메일
     * @return 로그인할 회원. 같은 이메일의 다른 회원이 이미 있으면 빈 값 (자동으로 합치지 않는다)
     */
    public Optional<User> findOrCreate(OAuthProvider provider, String providerUserId, String verifiedEmail,
                                       String name) {
        try {
            return transaction.execute(status -> doFindOrCreate(provider, providerUserId, verifiedEmail, name));
        } catch (DataIntegrityViolationException e) {
            // 같은 계정이나 이메일이 확인과 저장 사이에 먼저 만들어진 경우: 새 트랜잭션에서 다시 본다
            return transaction.execute(status -> doFindOrCreate(provider, providerUserId, verifiedEmail, name));
        }
    }

    private Optional<User> doFindOrCreate(OAuthProvider provider, String providerUserId, String verifiedEmail,
                                          String name) {
        Optional<OAuthAccount> account = accounts.findByProviderAndProviderUserId(provider, providerUserId);
        if (account.isPresent()) {
            return users.findById(account.get().getUserId());
        }
        String email = UserService.normalizeEmail(verifiedEmail);
        if (users.existsByEmail(email)) {
            return Optional.empty();
        }
        User user = users.saveAndFlush(new User(shorten(name, email), email, null, null, clock.instant()));
        accounts.saveAndFlush(new OAuthAccount(user.getId(), provider, providerUserId, clock.instant()));
        return Optional.of(user);
    }

    /** 이름이 없으면 이메일의 앞부분을 쓰고, 칸에 맞게 줄인다 (이모지가 반으로 잘리지 않게 글자 단위) */
    static String shorten(String name, String email) {
        String value = name == null || name.isBlank() ? email.substring(0, email.indexOf('@')) : name.strip();
        if (value.codePointCount(0, value.length()) <= NAME_MAX) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, NAME_MAX));
    }
}
