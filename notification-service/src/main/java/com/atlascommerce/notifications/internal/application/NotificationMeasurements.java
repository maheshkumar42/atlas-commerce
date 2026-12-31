package com.atlascommerce.notifications.internal.application;

import com.atlascommerce.notifications.internal.domain.Notification.State;
import com.atlascommerce.notifications.internal.persistence.NotificationRepository;
import com.atlascommerce.platform.Measured;
import com.atlascommerce.platform.Measurement;
import io.micrometer.core.instrument.Tags;
import java.util.List;
import java.util.stream.Stream;
import org.springframework.stereotype.Component;

@Component
class NotificationMeasurements implements Measured {

  private final NotificationRepository notifications;

  NotificationMeasurements(NotificationRepository notifications) {
    this.notifications = notifications;
  }

  @Override
  public List<Measurement> measurements() {
    return Stream.of(State.PENDING, State.FAILED)
        .map(state ->
            new Measurement(
                "atlas.emails",
                "Emails that wait, or that we gave up",
                Tags.of("state", state.name()),
                () -> notifications.count(null, state)))
        .toList();
  }
}
