package com.iflytek.dshhub.infra.jpa;

import com.iflytek.dshhub.domain.user.UserAccount;
import java.util.Optional;

public interface UserAccountFreshLock {
    Optional<UserAccount> findLockedFreshById(String id);
}
