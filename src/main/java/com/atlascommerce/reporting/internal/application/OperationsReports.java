package com.atlascommerce.reporting.internal.application;

import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Shows how well payments and shipping work. */
@Service
@Transactional(readOnly = true)
public class OperationsReports {

  /**
   * What happened to payments on one day in UTC.
   *
   * @param declined the bank refused to hold the money
   * @param captureRefused the provider refused to take money that was held
   * @param declinedPercent of all payments that got an answer
   */
  public record PaymentDay(
      LocalDate day, long authorized, long declined, long captureRefused, double declinedPercent) {}

  /**
   * How fast the orders of one day reached the customers.
   *
   * @param orders confirmed and not cancelled
   * @param hoursToShip half of the parcels left faster than this. Null if none has left.
   * @param hoursToDeliver from leaving the warehouse to the customer. Null if none has arrived.
   */
  public record ShippingDay(
      LocalDate day,
      long orders,
      long shipped,
      long delivered,
      long failed,
      Double hoursToShip,
      Double hoursToDeliver) {}

  private final JdbcClient jdbc;

  OperationsReports(JdbcClient jdbc) {
    this.jdbc = jdbc;
  }

  /** Returns the newest day first, without the days that had no payments. */
  public List<PaymentDay> findPaymentDays(LocalDate from, LocalDate to) {
    return jdbc.sql(
            """
            SELECT day, authorized, declined, capture_refused,
                coalesce(round(100.0 * declined / nullif(authorized + declined, 0), 1), 0)
                    AS declined_percent
            FROM reporting.payment_day
            WHERE day BETWEEN :from AND :to
            ORDER BY day DESC
            """)
        .param("from", from)
        .param("to", to)
        .query(PaymentDay.class)
        .list();
  }

  /** Returns the newest day first. The day is the one on which the customer ordered. */
  public List<ShippingDay> findShippingDays(LocalDate from, LocalDate to) {
    return jdbc.sql(
            """
            SELECT (placed_at AT TIME ZONE 'UTC')::date AS day,
                count(*) AS orders,
                count(shipped_at) AS shipped,
                count(delivered_at) AS delivered,
                count(delivery_failed_at) AS failed,
                round((percentile_cont(0.5) WITHIN GROUP (
                    ORDER BY extract(epoch FROM shipped_at - confirmed_at) / 3600))::numeric, 1)
                    AS hours_to_ship,
                round((percentile_cont(0.5) WITHIN GROUP (
                    ORDER BY extract(epoch FROM delivered_at - shipped_at) / 3600))::numeric, 1)
                    AS hours_to_deliver
            FROM reporting.sale
            WHERE state = 'CONFIRMED'
                AND placed_at >= :from::date::timestamp AT TIME ZONE 'UTC'
                AND placed_at < (:to::date + 1)::timestamp AT TIME ZONE 'UTC'
            GROUP BY day
            ORDER BY day DESC
            """)
        .param("from", from)
        .param("to", to)
        .query(ShippingDay.class)
        .list();
  }
}
