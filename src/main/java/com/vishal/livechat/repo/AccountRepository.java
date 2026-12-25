package com.vishal.livechat.repo;

import com.vishal.livechat.domain.UserAccount;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountRepository extends JpaRepository<UserAccount, Long> {

    Optional<UserAccount> findByUsernameLower(String usernameLower);

    boolean existsByUsernameLower(String usernameLower);
}
