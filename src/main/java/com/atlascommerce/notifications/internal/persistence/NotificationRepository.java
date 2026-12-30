package com.atlascommerce.notifications.internal.persistence;

import com.atlascommerce.notifications.internal.domain.Notification;
import com.atlascommerce.notifications.internal.domain.NotificationType;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class NotificationRepository {

  private final JdbcClient jdbc;

  NotificationRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** The time of the first event that customers get an email about. */
  public Instant sendingSince() {
    return jdbc.sql("SELECT sending_since FROM notifications.settings")
        .query(Instant.class)
        .single();
  }

  public void saveCustomer(UUID orderId, UUID customerId) {
    jdbc.sql(
            """
            INSERT INTO notifications.order_customer (order_id, customer_id)
            VALUES (:orderId, :customerId)
            ON CONFLICT DO NOTHING
            """)
        .param("orderId", orderId)
        .param("customerId", customerId)
        .update();
  }

  /** Returns nothing if the first event of the order has not arrived yet. */
  public Optional<UUID> findCustomer(UUID orderId) {
    return jdbc.sql("SELECT customer_id FROM notifications.order_customer WHERE order_id = ?")
        .param(orderId)
        .query(UUID.class)
        .optional();
  }

  public void add(UUID id, UUID orderId, NotificationType type, String detail) {
    jdbc.sql(
            """
            INSERT INTO notifications.notification (id, order_id, type, detail)
            VALUES (:id, :orderId, :type, :detail)
            """)
        .param("id", id)
        .param("orderId", orderId)
        .param("type", type.name())
        .param("detail", detail)
        .update();
  }

  /**
   * Locks the next notification to send. Other servers skip it instead of waiting.
   *
   * <p>Emails about the same order go out one after another, so "delivered" never comes before
   * "shipped".
   */
  public Optional<Notification> lockNextDue() {
    return jdbc.sql(
            """
            SELECT * FROM notifications.notification AS next
            WHERE next_attempt_at <= now() AND NOT EXISTS (
                SELECT 1 FROM notifications.notification AS earlier
                WHERE earlier.order_id = next.order_id AND earlier.position < next.position
                    AND earlier.state = 'PENDING')
            ORDER BY next_attempt_at
            LIMIT 1
            FOR UPDATE SKIP LOCKED
            """)
        .query(Notification.class)
        .optional();
  }

  public void startAttempt(UUID id, Instant nextAttemptAt) {
    jdbc.sql(
            """
            UPDATE notifications.notification
            SET attempts = attempts + 1, next_attempt_at = :nextAttemptAt
            WHERE id = :id
            """)
        .param("id", id)
        .param("nextAttemptAt", nextAttemptAt.atOffset(ZoneOffset.UTC))
        .update();
  }

  public void sent(UUID id) {
    jdbc.sql(
            """
            UPDATE notifications.notification
            SET state = 'SENT', sent_at = now(), next_attempt_at = NULL, last_problem = NULL
            WHERE id = ?
            """)
        .param(id)
        .update();
  }

  public void attemptFailed(UUID id, String problem, boolean giveUp) {
    jdbc.sql(
            """
            UPDATE notifications.notification
            SET last_problem = left(:problem, 100),
                state = CASE WHEN :giveUp THEN 'FAILED' ELSE state END,
                next_attempt_at = CASE WHEN :giveUp THEN NULL ELSE next_attempt_at END
            WHERE id = :id AND state = 'PENDING'
            """)
        .param("id", id)
        .param("problem", problem)
        .param("giveUp", giveUp)
        .update();
  }

  /** Starts from the beginning, even if it was already sent. */
  public Optional<Notification> sendAgain(UUID id) {
    return jdbc.sql(
            """
            UPDATE notifications.notification
            SET state = 'PENDING', attempts = 0, pending_since = now(), next_attempt_at = now(),
                last_problem = NULL, sent_at = NULL
            WHERE id = ?
            RETURNING *
            """)
        .param(id)
        .query(Notification.class)
        .optional();
  }

  /** Returns the newest first. Without an order or a state, it returns all of them. */
  public List<Notification> find(UUID orderId, Notification.State state, int offset, int limit) {
    return jdbc.sql(
            """
            SELECT * FROM notifications.notification
            WHERE (:orderId::uuid IS NULL OR order_id = :orderId)
                AND (:state::text IS NULL OR state = :state)
            ORDER BY position DESC
            LIMIT :limit OFFSET :offset
            """)
        .param("orderId", orderId)
        .param("state", state == null ? null : state.name())
        .param("limit", limit)
        .param("offset", offset)
        .query(Notification.class)
        .list();
  }

  public long count(UUID orderId, Notification.State state) {
    return jdbc.sql(
            """
            SELECT count(*) FROM notifications.notification
            WHERE (:orderId::uuid IS NULL OR order_id = :orderId)
                AND (:state::text IS NULL OR state = :state)
            """)
        .param("orderId", orderId)
        .param("state", state == null ? null : state.name())
        .query(Long.class)
        .single();
  }

  /** Counts emails that customers have been waiting for too long. */
  public long countLate() {
    return jdbc.sql(
            """
            SELECT count(*) FROM notifications.notification
            WHERE next_attempt_at IS NOT NULL AND pending_since < now() - interval '1 hour'
            """)
        .query(Long.class)
        .single();
  }
}
