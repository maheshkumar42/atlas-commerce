package com.atlascommerce.identity.internal.persistence;

import com.atlascommerce.identity.internal.domain.UserAccount;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;

public interface UserRepository extends JpaRepository<UserAccount, UUID> {

  Optional<UserAccount> findByEmail(String email);

  /** Makes a login and a password change of the same user wait for each other. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT u FROM UserAccount u WHERE u.id = :id")
  Optional<UserAccount> findAndLock(UUID id);
}
