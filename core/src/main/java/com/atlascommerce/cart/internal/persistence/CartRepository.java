package com.atlascommerce.cart.internal.persistence;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Stores carts with plain SQL, because a cart is only a list of SKUs and quantities. */
@Repository
public class CartRepository {

  /** A cart that was not changed for this long is treated as empty. */
  private static final Duration TIME_LIMIT = Duration.ofDays(30);

  public record Line(String sku, int quantity) {}

  /** A cart without names and prices. The revision is null if the customer has no cart. */
  public record SavedCart(UUID revision, UUID promotionId, List<Line> lines) {}

  private final JdbcClient jdbc;

  CartRepository(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  public List<Line> findLines(UUID customerId) {
    return jdbc.sql(
            """
            SELECT item.sku, item.quantity
            FROM cart.cart_item item
            JOIN cart.cart cart ON cart.customer_id = item.customer_id
            WHERE cart.customer_id = :customerId
                AND cart.updated_at > now() - make_interval(secs => :limit)
            ORDER BY item.added_at, item.sku
            """)
        .param("customerId", customerId)
        .param("limit", TIME_LIMIT.toSeconds())
        .query(Line.class)
        .list();
  }

  /**
   * Loads the whole cart with one query. So the revision always belongs to the items, without a
   * transaction, and a database connection is busy only for a moment.
   */
  public SavedCart find(UUID customerId) {
    record Row(UUID revision, UUID promotionId, String sku, Integer quantity) {}
    List<Row> rows =
        jdbc.sql(
                """
                -- An old cart keeps its revision, but is not "current", so it has nothing in it.
                SELECT cart.revision, current.promotion_id, item.sku, item.quantity
                FROM cart.cart cart
                LEFT JOIN cart.cart current ON current.customer_id = cart.customer_id
                    AND current.updated_at > now() - make_interval(secs => :limit)
                LEFT JOIN cart.cart_item item ON item.customer_id = current.customer_id
                WHERE cart.customer_id = :customerId
                ORDER BY item.added_at, item.sku
                """)
            .param("customerId", customerId)
            .param("limit", TIME_LIMIT.toSeconds())
            .query(Row.class)
            .list();
    if (rows.isEmpty()) {
      return new SavedCart(null, null, List.of());
    }
    List<Line> lines =
        rows.stream()
            .filter(row -> row.sku() != null)
            .map(row -> new Line(row.sku(), row.quantity()))
            .toList();
    return new SavedCart(rows.getFirst().revision(), rows.getFirst().promotionId(), lines);
  }

  /**
   * Creates the cart if needed, and locks it until the transaction ends. Call this before every
   * change, so two browser tabs cannot change the same cart at the same moment.
   */
  public void open(UUID customerId) {
    boolean expired =
        jdbc.sql(
                """
                INSERT INTO cart.cart AS cart (customer_id, updated_at) VALUES (:customerId, now())
                ON CONFLICT (customer_id) DO UPDATE SET customer_id = excluded.customer_id
                RETURNING cart.updated_at <= now() - make_interval(secs => :limit)
                """)
            .param("customerId", customerId)
            .param("limit", TIME_LIMIT.toSeconds())
            .query(Boolean.class)
            .single();
    if (expired) {
      clear(customerId);
    }
    jdbc.sql(
            """
            UPDATE cart.cart SET updated_at = now(), revision = gen_random_uuid()
            WHERE customer_id = :customerId
            """)
        .param("customerId", customerId)
        .update();
  }

  public void setQuantity(UUID customerId, String sku, int quantity) {
    jdbc.sql(
            """
            INSERT INTO cart.cart_item (customer_id, sku, quantity)
            VALUES (:customerId, :sku, :quantity)
            ON CONFLICT (customer_id, sku) DO UPDATE SET quantity = excluded.quantity
            """)
        .param("customerId", customerId)
        .param("sku", sku)
        .param("quantity", quantity)
        .update();
  }

  public void remove(UUID customerId, String sku) {
    jdbc.sql("DELETE FROM cart.cart_item WHERE customer_id = :customerId AND sku = :sku")
        .param("customerId", customerId)
        .param("sku", sku)
        .update();
  }

  public void setPromotion(UUID customerId, UUID promotionId) {
    jdbc.sql(
            """
            UPDATE cart.cart SET promotion_id = :promotionId WHERE customer_id = :customerId
            """)
        .param("customerId", customerId)
        .param("promotionId", promotionId)
        .update();
  }

  public void clear(UUID customerId) {
    jdbc.sql("DELETE FROM cart.cart_item WHERE customer_id = :customerId")
        .param("customerId", customerId)
        .update();
    setPromotion(customerId, null);
  }

  /** Also deletes the items. A change that is still being saved wins, because it has the lock. */
  public void deleteIfUnchanged(UUID customerId, UUID revision) {
    jdbc.sql("DELETE FROM cart.cart WHERE customer_id = :customerId AND revision = :revision")
        .param("customerId", customerId)
        .param("revision", revision)
        .update();
  }

  public int deleteExpired() {
    return jdbc.sql(
            "DELETE FROM cart.cart WHERE updated_at <= now() - make_interval(secs => :limit)")
        .param("limit", TIME_LIMIT.toSeconds())
        .update();
  }
}
