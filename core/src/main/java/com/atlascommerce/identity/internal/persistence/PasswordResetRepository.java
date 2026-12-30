package com.atlascommerce.identity.internal.persistence;

import com.atlascommerce.identity.internal.domain.PasswordReset;
import java.time.Instant;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface PasswordResetRepository extends JpaRepository<PasswordReset, UUID> {

  @Modifying
  @Query("DELETE FROM PasswordReset r WHERE r.expiresAt <= :now")
  void deleteExpired(Instant now);
}
