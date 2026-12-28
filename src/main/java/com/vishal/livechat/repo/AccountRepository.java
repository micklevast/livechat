package com.vishal.livechat.repo;

import com.vishal.livechat.domain.UserAccount;
import java.util.Collection;
import org.springframework.data.domain.Pageable;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AccountRepository extends JpaRepository<UserAccount, Long> {

    Optional<UserAccount> findByUsernameLower(String usernameLower);

    boolean existsByUsernameLower(String usernameLower);

    /** Names starting with the text (case-insensitive because the column is lower-case), alphabetical. */
    List<UserAccount> findByUsernameLowerStartingWithOrderByUsernameLowerAsc(String prefixLower, Pageable page);

    /** Used to show members with the capitalisation they registered with. */
    List<UserAccount> findByUsernameLowerIn(Collection<String> usernamesLower);
}
