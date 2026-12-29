package com.atlascommerce.identity.internal.persistence;

import com.atlascommerce.identity.internal.domain.LoginSession;
import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface LoginSessionRepository extends JpaRepository<LoginSession, UUID> {

  /** Lets only one request at a time use a refresh token. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT s FROM LoginSession s WHERE s.id = :id")
  Optional<LoginSession> findAndLock(UUID id);

  @Modifying
  @Query("DELETE FROM LoginSession s WHERE s.userId = :userId")
  void deleteByUser(UUID userId);

  @Modifying
  @Query("DELETE FROM LoginSession s WHERE s.expiresAt <= :now")
  void deleteExpired(Instant now);
}
