package com.atlascommerce.payments.internal.application;

import com.atlascommerce.platform.Measured;
import com.atlascommerce.platform.Measurement;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
class PaymentMeasurements implements Measured {

  private final ReconciliationService reconciliations;

  PaymentMeasurements(ReconciliationService reconciliations) {
    this.reconciliations = reconciliations;
  }

  @Override
  public List<Measurement> measurements() {
    return List.of(
        new Measurement(
            "atlas.payments.discrepancies",
            "Differences to the payment provider in the last daily comparison",
            () ->
                reconciliations.findLatest().stream()
                    .findFirst()
                    .map(ReconciliationSummary::discrepancies)
                    .orElse(0)));
  }
}
