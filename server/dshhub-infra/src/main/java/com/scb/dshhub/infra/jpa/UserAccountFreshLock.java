package com.scb.dshhub.infra.jpa;

import com.scb.dshhub.domain.user.UserAccount;
import java.util.Optional;

public interface UserAccountFreshLock {
    Optional<UserAccount> findLockedFreshById(String id);
}
