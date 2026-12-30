package com.atlascommerce.notifications.internal.application;

import com.atlascommerce.notifications.internal.domain.Notification;
import com.atlascommerce.notifications.internal.persistence.NotificationRepository;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.NotFoundException;
import com.atlascommerce.platform.PageView;
import java.util.UUID;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Shows which emails customers got, and sends them again. */
@Service
public class NotificationService {

  private final NotificationRepository notifications;
  private final AuditLog audit;

  NotificationService(NotificationRepository notifications, AuditLog audit) {
    this.notifications = notifications;
    this.audit = audit;
  }

  /**
   * Finds emails, newest first.
   *
   * @param orderId only emails about this order, or null for all
   * @param state only emails in this state, or null for all
   */
  @Transactional(readOnly = true)
  public PageView<Notification> find(UUID orderId, Notification.State state, int page, int size) {
    var request = PageRequest.of(page, size);
    return PageView.of(
        new PageImpl<>(
            notifications.find(orderId, state, Math.toIntExact(request.getOffset()), size),
            request,
            notifications.count(orderId, state)));
  }

  @Transactional
  public Notification sendAgain(UUID id) {
    var notification =
        notifications
            .sendAgain(id)
            .orElseThrow(() -> new NotFoundException("Email " + id + " does not exist."));
    audit.record("email.sent-again", id, "Order " + notification.orderId());
    return notification;
  }
}
