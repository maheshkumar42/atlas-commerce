package com.atlascommerce.identity.internal.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.atlascommerce.IdentityServiceTestConfiguration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

@SpringBootTest
@Import(IdentityServiceTestConfiguration.class)
class IdentityJobsTests {

  @Autowired private IdentityJobs jobs;
  @Autowired private JdbcClient jdbc;

  @Test
  void deletesOnlyWhatHasExpired() {
    UUID expired = addUserWithEverything("-1 minute", "-16 minutes");
    UUID valid = addUserWithEverything("1 minute", "-14 minutes");

    jobs.deleteExpired();

    assertThat(remaining("login_session", "user_id", expired, valid)).containsExactly(valid);
    assertThat(remaining("password_reset", "user_id", expired, valid)).containsExactly(valid);
    assertThat(remaining("login_attempt", "encode(email_hash, 'escape')::uuid", expired, valid))
        .containsExactly(valid);
  }

  /** The ID of the user is also the ID of everything else. */
  private UUID addUserWithEverything(String expires, String firstAttempt) {
    var id = UUID.randomUUID();
    for (String sql :
        List.of(
            """
            INSERT INTO identity.user_account
            VALUES (:id, :id || '@example.com', 'none', true, 0, now(), now())
            """,
            """
            INSERT INTO identity.login_session (id, user_id, token_hash, expires_at)
            VALUES (:id, :id, '', now() + :expires::interval)
            """,
            """
            INSERT INTO identity.password_reset (user_id, token_hash, created_at, expires_at)
            VALUES (:id, '', now(), now() + :expires::interval)
            """,
            """
            INSERT INTO identity.login_attempt (email_hash, attempts, started_at)
            VALUES (:id::text::bytea, 1, now() + :firstAttempt::interval)
            """)) {
      jdbc.sql(sql)
          .param("id", id)
          .param("expires", expires)
          .param("firstAttempt", firstAttempt)
          .update();
    }
    return id;
  }

  private List<UUID> remaining(String table, String id, UUID... users) {
    return jdbc.sql("SELECT " + id + " FROM identity." + table + " WHERE " + id + " IN (:users)")
        .param("users", List.of(users))
        .query(UUID.class)
        .list();
  }
}
