package com.atlascommerce.identity.internal.persistence;

import java.time.Duration;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class LoginAttemptRepository {

  /** How often a password was checked in the current period, and when that period ends. */
  public record Attempts(int attempts, long secondsLeft) {}

  private final JdbcClient jdbc;

  LoginAttemptRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Counts one more attempt. A single statement, so parallel attempts are all counted. */
  public Attempts add(byte[] emailHash, Duration period) {
    return jdbc.sql(
            """
            INSERT INTO identity.login_attempt AS attempt (email_hash, attempts, started_at)
            VALUES (:emailHash, 1, now())
            ON CONFLICT (email_hash) DO UPDATE SET
                attempts = CASE WHEN attempt.started_at <= now() - make_interval(secs => :period)
                    THEN 1 ELSE attempt.attempts + 1 END,
                started_at = CASE WHEN attempt.started_at <= now() - make_interval(secs => :period)
                    THEN now() ELSE attempt.started_at END
            RETURNING attempts,
                ceil(extract(epoch FROM started_at - now()) + :period)::bigint AS seconds_left
            """)
        .param("emailHash", emailHash)
        .param("period", period.toSeconds())
        .query(Attempts.class)
        .single();
  }

  public void clear(byte[] emailHash) {
    jdbc.sql("DELETE FROM identity.login_attempt WHERE email_hash = :emailHash")
        .param("emailHash", emailHash)
        .update();
  }

  public void deleteOlderThan(Duration period) {
    jdbc.sql(
            """
            DELETE FROM identity.login_attempt
            WHERE started_at <= now() - make_interval(secs => :period)
            """)
        .param("period", period.toSeconds())
        .update();
  }
}
