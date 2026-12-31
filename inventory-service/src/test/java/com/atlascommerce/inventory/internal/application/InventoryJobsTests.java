package com.atlascommerce.inventory.internal.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.atlascommerce.platform.JobLease;
import org.junit.jupiter.api.Test;

class InventoryJobsTests {

  private final JobLease lease = mock(JobLease.class);
  private final StockReconciliation reconciliation = mock(StockReconciliation.class);
  private final InventoryJobs jobs =
      new InventoryJobs(lease, mock(ReservationService.class), reconciliation);

  @Test
  void onlyOneCopyReportsDiscrepancies() {
    when(lease.acquire(eq("stock-reconciliation"), any())).thenReturn(false);
    jobs.reportDiscrepancies();
    verify(reconciliation, never()).findDiscrepancies();

    when(lease.acquire(eq("stock-reconciliation"), any())).thenReturn(true);
    jobs.reportDiscrepancies();
    verify(reconciliation).findDiscrepancies();
  }
}
