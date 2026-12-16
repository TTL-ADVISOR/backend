package com.ttladvisor.user.repository;

import com.ttladvisor.user.domain.entity.OAuthAccount;
import com.ttladvisor.user.domain.enums.OAuthProvider;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface OAuthAccountRepository extends JpaRepository<OAuthAccount, Long> {

    Optional<OAuthAccount> findByProviderAndProviderUserId(OAuthProvider provider, String providerUserId);
}
