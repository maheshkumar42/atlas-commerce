package com.atlascommerce.platform;

import java.time.Duration;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Lets only one server at a time do a job. If that server stops, another one takes over when the
 * lease ends.
 */
@Component
public class JobLease {

  private final UUID server = UUID.randomUUID();
  private final JdbcClient jdbc;

  JobLease(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Gets or extends the lease. Returns false while another server has it. */
  public boolean acquire(String job, Duration duration) {
    return acquire(job, duration, server);
  }

  boolean acquire(String job, Duration duration, UUID holder) {
    // Uses only the clock of the database, because the clocks of the servers can differ.
    return jdbc.sql(
                """
                INSERT INTO platform.job_lease AS lease (job, holder, expires_at)
                VALUES (:job, :holder, now() + :seconds * interval '1 second')
                ON CONFLICT (job) DO UPDATE
                    SET holder = excluded.holder, expires_at = excluded.expires_at
                    WHERE lease.holder = excluded.holder OR lease.expires_at < now()
                """)
            .param("job", job)
            .param("holder", holder)
            .param("seconds", duration.toSeconds())
            .update()
        == 1;
  }
}
