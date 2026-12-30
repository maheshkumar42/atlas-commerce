package com.atlascommerce.payments.internal.domain;

import com.atlascommerce.platform.BaseEntity;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderColumn;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** The saved result of comparing our payments with the provider's records. It never changes. */
@Entity
@Table(schema = "payments", name = "reconciliation")
public class Reconciliation extends BaseEntity {

  @Column(nullable = false, updatable = false)
  private Instant periodStart;

  /** How many payments both sides had. */
  @Column(nullable = false, updatable = false)
  private int compared;

  @Column(nullable = false, updatable = false)
  private int discrepancyCount;

  @ElementCollection
  @CollectionTable(
      schema = "payments",
      name = "discrepancy",
      joinColumns = @JoinColumn(name = "reconciliation_id"))
  @OrderColumn(name = "position")
  private List<Discrepancy> discrepancies = new ArrayList<>();

  /** Required by JPA. */
  protected Reconciliation() {}

  public Reconciliation(Instant periodStart, int compared, List<Discrepancy> discrepancies) {
    this.periodStart = periodStart;
    this.compared = compared;
    this.discrepancyCount = discrepancies.size();
    this.discrepancies.addAll(discrepancies);
  }

  public Instant getPeriodStart() {
    return periodStart;
  }

  public int getCompared() {
    return compared;
  }

  public int getDiscrepancyCount() {
    return discrepancyCount;
  }

  public List<Discrepancy> getDiscrepancies() {
    return List.copyOf(discrepancies);
  }
}
