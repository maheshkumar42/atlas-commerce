package com.atlascommerce.reporting.internal.application;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads the sales reports. They are usually about a second behind the orders. */
@Service
@Transactional(readOnly = true)
public class SalesReports {

  /**
   * All orders placed on one day in UTC, and what became of them. Amounts are in USD.
   *
   * @param orders all orders, whatever happened to them
   * @param confirmed how many of them are paid and not cancelled
   * @param confirmedTotal what customers agreed to pay for the confirmed ones
   * @param captured the money we received
   */
  public record Day(
      LocalDate day,
      long orders,
      long confirmed,
      long cancelled,
      long rejected,
      BigDecimal confirmedTotal,
      BigDecimal captured,
      BigDecimal refunded) {}

  /**
   * @param sales in USD, before discounts, tax and shipping
   */
  public record BestSeller(String sku, String name, long quantity, BigDecimal sales) {}

  private final JdbcClient jdbc;

  SalesReports(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Returns the newest day first, without the days that had no orders. */
  public List<Day> findDays(LocalDate from, LocalDate to) {
    return jdbc.sql(
            """
            SELECT (placed_at AT TIME ZONE 'UTC')::date AS day,
                count(*) AS orders,
                count(*) FILTER (WHERE state = 'CONFIRMED') AS confirmed,
                count(*) FILTER (WHERE state = 'CANCELLED') AS cancelled,
                count(*) FILTER (WHERE state = 'REJECTED') AS rejected,
                coalesce(sum(total) FILTER (WHERE state = 'CONFIRMED'), 0.00) AS confirmed_total,
                sum(captured) AS captured,
                sum(refunded) AS refunded
            FROM reporting.sale
            WHERE placed_at >= :from::date::timestamp AT TIME ZONE 'UTC'
                AND placed_at < (:to::date + 1)::timestamp AT TIME ZONE 'UTC'
            GROUP BY day
            ORDER BY day DESC
            """)
        .param("from", from)
        .param("to", to)
        .query(Day.class)
        .list();
  }

  /** Returns the 20 products of which most were sold, in confirmed orders. */
  public List<BestSeller> findBestSellers(LocalDate from, LocalDate to) {
    return jdbc.sql(
            """
            SELECT line.sku,
                (array_agg(line.name ORDER BY sale.placed_at DESC))[1] AS name,
                sum(line.quantity) AS quantity,
                sum(line.quantity * line.unit_price) AS sales
            FROM reporting.sale
            JOIN reporting.sale_line AS line USING (order_id)
            WHERE sale.state = 'CONFIRMED'
                AND placed_at >= :from::date::timestamp AT TIME ZONE 'UTC'
                AND placed_at < (:to::date + 1)::timestamp AT TIME ZONE 'UTC'
            GROUP BY line.sku
            ORDER BY quantity DESC, line.sku
            LIMIT 20
            """)
        .param("from", from)
        .param("to", to)
        .query(BestSeller.class)
        .list();
  }
}
