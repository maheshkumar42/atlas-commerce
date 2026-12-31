package com.atlascommerce.inventory.internal.application;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.atlascommerce.platform.JobLease;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InventoryJobsTests {

  private final ReservationService reservations = mock(ReservationService.class);
  private final JobLease lease = mock(JobLease.class);
  private final StockReconciliation reconciliation = mock(StockReconciliation.class);
  private final InventoryJobs jobs = new InventoryJobs(lease, reservations, reconciliation);

  @Test
  void aBrokenReservationDoesNotStopTheOthers() {
    var broken = UUID.randomUUID();
    var good = UUID.randomUUID();
    when(reservations.findOverdue(anyInt())).thenReturn(List.of(broken, good));
    doThrow(new IllegalStateException("Bug")).when(reservations).expireIfOverdue(broken);

    jobs.expireReservations();

    verify(reservations).expireIfOverdue(good);
  }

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
