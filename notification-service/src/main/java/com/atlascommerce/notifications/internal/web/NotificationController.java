package com.atlascommerce.notifications.internal.web;

import com.atlascommerce.notifications.internal.application.NotificationService;
import com.atlascommerce.notifications.internal.domain.Notification;
import com.atlascommerce.platform.Access;
import com.atlascommerce.platform.PageRequest;
import com.atlascommerce.platform.PageView;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springdoc.core.annotations.ParameterObject;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Emails to customers, for order managers. The address is not shown. */
@RestController
@PreAuthorize(Access.MANAGE_ORDERS)
@RequestMapping("/api/v1/notifications")
class NotificationController {

  private final NotificationService notifications;

  NotificationController(NotificationService notifications) {
    this.notifications = notifications;
  }

  /** Newest first. State FAILED shows the emails that we gave up on. */
  @GetMapping
  PageView<Notification> find(
      @RequestParam(required = false) UUID orderId,
      @RequestParam(required = false) Notification.State state,
      @Valid @ParameterObject @ModelAttribute PageRequest page) {
    return notifications.find(orderId, state, page.page(), page.size());
  }

  /** Sends an email again within seconds, for example because the customer lost it. */
  @PostMapping("/{id}/send-again")
  Notification sendAgain(@PathVariable UUID id) {
    return notifications.sendAgain(id);
  }
}
