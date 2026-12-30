package com.atlascommerce.payments.internal.web;

import com.atlascommerce.payments.internal.application.ReconciliationService;
import com.atlascommerce.payments.internal.application.ReconciliationSummary;
import com.atlascommerce.payments.internal.application.ReconciliationView;
import com.atlascommerce.platform.Access;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Compares our payments with the provider's records. It also runs every night. */
@RestController
@PreAuthorize(Access.MANAGE_PAYMENTS)
@RequestMapping("/api/v1/payment-reconciliations")
class ReconciliationController {

  private final ReconciliationService reconciliation;

  ReconciliationController(ReconciliationService reconciliation) {
    this.reconciliation = reconciliation;
  }

  @GetMapping
  List<ReconciliationSummary> findLatest() {
    return reconciliation.findLatest();
  }

  @GetMapping("/{id}")
  ReconciliationView get(@PathVariable UUID id) {
    return reconciliation.get(id);
  }

  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  ReconciliationView run() {
    return reconciliation.run();
  }
}
