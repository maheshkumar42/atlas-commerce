package com.atlascommerce.platform;

import java.util.List;
import org.slf4j.MDC;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Remembers who did what. Never put passwords, tokens or personal data in it. */
@Component
public class AuditLog {

  private final JdbcClient jdbc;

  AuditLog(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Records an action of the current user.
   *
   * <p>It must be called in the transaction that makes the change. Then both are saved, or neither.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void record(String action, Object subject, String details) {
    var user = SecurityContextHolder.getContext().getAuthentication();
    save(user == null ? "system" : actorName(user.getName()), action, subject, details);
  }

  /** Records something a user did to their own account while not signed in yet. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recordOwnAction(String action, Object userId, String details) {
    save(userId.toString(), action, userId, details);
  }

  @Transactional(readOnly = true)
  public List<AuditEntry> find(String actor, String subject, long beforeId) {
    return jdbc.sql(
            """
            SELECT * FROM platform.audit_entry
            WHERE id < :beforeId
                AND (:actor::text IS NULL OR actor = :actor)
                AND (:subject::text IS NULL OR subject = :subject)
            ORDER BY id DESC
            LIMIT 100
            """)
        .param("beforeId", beforeId)
        .param("actor", actor)
        .param("subject", subject)
        .query(AuditEntry.class)
        .list();
  }

  private static String actorName(String name) {
    return "anonymousUser".equals(name) ? "anonymous" : name;
  }

  private void save(String actor, String action, Object subject, String details) {
    jdbc.sql(
            """
            INSERT INTO platform.audit_entry (actor, action, subject, details, correlation_id)
            VALUES (:actor, :action, :subject, :details, :correlationId)
            """)
        .param("actor", actor)
        .param("action", action)
        .param("subject", subject.toString())
        .param("details", details)
        .param("correlationId", MDC.get(CorrelationIdFilter.MDC_KEY))
        .update();
  }
}
