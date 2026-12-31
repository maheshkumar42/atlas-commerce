package com.atlascommerce.platform;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Asks for all measurements regularly.
 *
 * <p>Several servers report the same number about the same database. So use the maximum in
 * dashboards, and not the sum.
 */
@Component
class MeasurementJob {

  private static final Logger log = LoggerFactory.getLogger(MeasurementJob.class);

  private final List<Measurement> measurements;
  private final Map<Measurement, Double> latest = new ConcurrentHashMap<>();

  MeasurementJob(List<Measured> measured, MeterRegistry metrics) {
    this.measurements =
        measured.stream().flatMap(source -> source.measurements().stream()).toList();
    for (Measurement measurement : measurements) {
      Gauge.builder(measurement.name(), () -> latest.getOrDefault(measurement, Double.NaN))
          .description(measurement.description())
          .tags(measurement.tags())
          .register(metrics);
    }
  }

  @Scheduled(initialDelay = 5, fixedDelay = 15, timeUnit = TimeUnit.SECONDS)
  void measureAll() {
    for (Measurement measurement : measurements) {
      try {
        latest.put(measurement, measurement.source().get().doubleValue());
      } catch (RuntimeException e) {
        // An old number would look as if everything was fine. No number shows a gap.
        latest.remove(measurement);
        log.warn("Could not measure {}: {}", measurement.name(), e.toString());
      }
    }
  }
}
