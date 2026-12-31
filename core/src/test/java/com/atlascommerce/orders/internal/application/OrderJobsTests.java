package com.atlascommerce.orders.internal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.atlascommerce.orders.internal.persistence.OrderRepository;
import com.atlascommerce.platform.UnavailableException;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class OrderJobsTests {

  private final OrderRepository orders = mock(OrderRepository.class);
  private final OrderProcess process = mock(OrderProcess.class);
  private final OrderJobs jobs = new OrderJobs(orders, process);

  @Test
  void aBrokenOrderDoesNotStopTheOthers() {
    var broken = UUID.randomUUID();
    var waiting = UUID.randomUUID();
    var good = UUID.randomUUID();
    when(orders.findUnfinished(any(), any())).thenReturn(List.of(broken, waiting, good));
    doThrow(new IllegalStateException("Bug")).when(process).resumeIfDue(broken);
    doThrow(new UnavailableException("Down", null)).when(process).resumeIfDue(waiting);

    jobs.finishOrders();

    verify(process).resumeIfDue(good);
  }

  @Test
  void continuesUntilNothingIsLeftButNotWhileEverythingFails() {
    var full = Stream.generate(UUID::randomUUID).limit(OrderJobs.BATCH_SIZE).toList();
    when(orders.findUnfinished(any(), any())).thenReturn(full, List.of());
    jobs.finishOrders();
    verify(orders, times(2)).findUnfinished(any(), any());

    when(orders.findUnfinished(any(), any())).thenReturn(full, List.of());
    doThrow(new IllegalStateException("The database is down")).when(process).resumeIfDue(any());
    jobs.finishOrders();
    verify(orders, times(3)).findUnfinished(any(), any());
  }

  @Test
  void reportsStuckOrders(CapturedOutput output) {
    jobs.reportStuckOrders();
    assertThat(output).doesNotContain("stuck");

    when(orders.countByLastProblemNotNullAndCreatedAtBefore(any())).thenReturn(2L);
    jobs.reportStuckOrders();

    assertThat(output).contains("2 orders are stuck");
  }
}
