package com.atlascommerce.notifications.internal.application;

import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.identity.Customers;
import com.atlascommerce.notifications.internal.domain.Email;
import com.atlascommerce.notifications.internal.domain.Notification;
import com.atlascommerce.notifications.internal.persistence.NotificationRepository;
import com.atlascommerce.platform.Backoff;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Sends the saved emails, and tries again if that fails. Running it on several servers at once is
 * safe.
 *
 * <p>If the server crashes after sending an email but before saving that, the customer gets it
 * twice. That is better than never.
 */
@Component
class NotificationSender {

  private static final Logger log = LoggerFactory.getLogger(NotificationSender.class);

  /** Then the mail server is probably down, and the other emails wait for the next round. */
  private static final int MAX_FAILURES_IN_A_ROW = 3;

  private final NotificationRepository notifications;
  private final Customers customers;
  private final Shipments shipments;
  private final MailSender mail;
  private final String sender;
  private final TransactionTemplate transaction;

  NotificationSender(
      NotificationRepository notifications,
      Customers customers,
      Shipments shipments,
      MailSender mail,
      @Value("${atlas.mail.sender}") String sender,
      TransactionTemplate transaction) {
    this.notifications = notifications;
    this.customers = customers;
    this.shipments = shipments;
    this.mail = mail;
    this.sender = sender;
    this.transaction = transaction;
  }

  @Scheduled(initialDelay = 5, fixedDelay = 5, timeUnit = TimeUnit.SECONDS)
  void sendDue() {
    int failures = 0;
    while (failures < MAX_FAILURES_IN_A_ROW) {
      var next = startNext();
      if (next.isEmpty()) {
        return;
      }
      failures = trySend(next.get()) ? 0 : failures + 1;
    }
  }

  @Scheduled(initialDelay = 1, fixedDelay = 5, timeUnit = TimeUnit.MINUTES)
  void reportLate() {
    long count = notifications.countLate();
    if (count > 0) {
      log.error("{} emails could not be sent for over an hour. Is the mail server down?", count);
    }
  }

  /** Plans the next attempt first, so that no other server sends the same email now. */
  private Optional<Notification> startNext() {
    return transaction.execute(status -> {
      var next = notifications.lockNextDue();
      next.ifPresent(notification ->
          notifications.startAttempt(
              notification.id(), Backoff.nextAttempt(notification.pendingSince(), Instant.now())));
      return next;
    });
  }

  private boolean trySend(Notification notification) {
    try {
      mail.send(message(notification));
    } catch (RuntimeException e) {
      // Only the type, because the message of the exception can contain the email address.
      String problem = e.getClass().getSimpleName();
      boolean giveUp = notification.isTooLate(Instant.now());
      log.warn(
          "Could not send email {}: {}{}",
          notification.id(),
          problem,
          giveUp ? ". We give up." : "");
      notifications.attemptFailed(notification.id(), problem, giveUp);
      return false;
    }
    notifications.sent(notification.id());
    return true;
  }

  private SimpleMailMessage message(Notification notification) {
    var orderId = notification.orderId();
    String address =
        notifications.findCustomer(orderId).flatMap(customers::findEmail).orElseThrow();
    var email = Email.about(notification, shipments.find(orderId).orElse(null));
    var message = new SimpleMailMessage();
    message.setFrom(sender);
    message.setTo(address);
    message.setSubject(email.subject());
    message.setText(email.text());
    return message;
  }
}
