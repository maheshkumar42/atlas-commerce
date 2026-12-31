package com.atlascommerce.notifications.internal.application;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.entry;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.Contracts;
import com.atlascommerce.FakeMailSender;
import com.atlascommerce.FakeServices;
import com.atlascommerce.ServiceTestConfiguration;
import com.atlascommerce.notifications.internal.domain.Notification;
import com.atlascommerce.notifications.internal.domain.Notification.State;
import com.atlascommerce.notifications.internal.domain.NotificationType;
import com.atlascommerce.notifications.internal.persistence.NotificationRepository;
import com.atlascommerce.platform.AuditEntry;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.EventInbox;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.stream.Collectors;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * From an event to the inbox of the customer, also while the mail server or another service is
 * down.
 *
 * <p>All events come from the folder "contracts", so we can read what the core really sends.
 */
@SpringBootTest
@ExtendWith(OutputCaptureExtension.class)
@AutoConfigureMockMvc
@Import(ServiceTestConfiguration.class)
class NotificationTests {

  @Autowired private NotificationMeasurements measurements;
  @Autowired private NotificationConsumer consumer;
  @Autowired private NotificationSender sender;
  @Autowired private NotificationService service;
  @Autowired private NotificationRepository notifications;
  @Autowired private TransactionTemplate transaction;
  @Autowired private EventInbox inbox;
  @Autowired private FakeServices services;
  @Autowired private FakeMailSender mail;
  @Autowired private MockMvcTester mvc;
  @Autowired private AuditLog audit;
  @Autowired private JdbcClient jdbc;

  private final UUID orderId = UUID.randomUUID();
  private final String email = "user-" + UUID.randomUUID() + "@example.com";
  private final UUID customer = UUID.randomUUID();

  @BeforeEach
  void startWithOneCustomer() {
    jdbc.sql("DELETE FROM notifications.notification").update();
    services.addCustomer(customer, email);
  }

  @AfterEach
  void repairEverything() {
    mail.setBroken(false);
    services.setBroken(false);
    services.setRejectingTokens(false);
  }

  @Test
  void followsTheOrderToTheCustomer() throws Exception {
    receive("order.placed.v1", Instant.now());
    receive("order.confirmed.v1", Instant.now());
    sender.sendDue();
    var confirmed = mail.next(email);
    assertThat(confirmed.getSubject()).isEqualTo("We received your order");
    assertThat(confirmed.getText()).contains(orderId.toString());

    receive("shipment.shipped.v1", Instant.now());
    sender.sendDue();
    assertThat(mail.next(email).getText()).contains("DHL", "TRACK-1");

    receive("shipment.delivery-failed.v1", Instant.now());
    receive("payment.refunded.v1", Instant.now());
    sender.sendDue();
    assertThat(mail.next(email).getText()).contains("Nobody was home.");
    assertThat(mail.next(email).getText()).contains("49.10 USD");
    assertThat(mail.isEmpty(email)).isTrue();
  }

  @Test
  void explainsWhyAnOrderWasRejected() throws Exception {
    receive("order.placed.v1", Instant.now());
    receive("order.rejected.v1", Instant.now());

    sender.sendDue();

    var rejected = mail.next(email);
    assertThat(rejected.getSubject()).isEqualTo("We cannot accept your order");
    assertThat(rejected.getText()).contains("Why", "You paid nothing.");
  }

  /** Fails for a new event, until somebody decides here whether customers get an email. */
  @Test
  void everyEventLeadsToTheRightEmailOrToNone() {
    var emails = new TreeMap<String, String>();
    for (String type : Contracts.eventTypes()) {
      UUID order = UUID.randomUUID();
      receive(type, order, Instant.now());
      emails.put(
          type,
          service.find(order, null, 0, 100).items().stream()
              .map(sent -> sent.type().name())
              .collect(Collectors.joining()));
    }

    assertThat(emails)
        .containsExactly(
            entry("order.cancelled.v1", "ORDER_CANCELLED"),
            entry("order.confirmed.v1", "ORDER_CONFIRMED"),
            entry("order.placed.v1", ""),
            entry("order.rejected.v1", "ORDER_REJECTED"),
            entry("payment.authorized.v1", ""),
            entry("payment.capture-failed.v1", ""),
            entry("payment.captured.v1", ""),
            entry("payment.declined.v1", ""),
            entry("payment.refunded.v1", "PAYMENT_REFUNDED"),
            entry("payment.voided.v1", ""),
            entry("shipment.delivered.v1", "ORDER_DELIVERED"),
            entry("shipment.delivery-failed.v1", "DELIVERY_FAILED"),
            entry("shipment.packed.v1", ""),
            entry("shipment.shipped.v1", "ORDER_SHIPPED"));
  }

  @Test
  void reportsEmailsThatWaitForMoreThanAnHour(CapturedOutput output) {
    receive("order.confirmed.v1", Instant.now());
    sender.reportLate();
    assertThat(output).doesNotContain("could not be sent for over an hour");

    jdbc.sql("UPDATE notifications.notification SET pending_since = now() - interval '61 minutes'")
        .update();
    sender.reportLate();

    assertThat(output).contains("1 emails could not be sent for over an hour");
  }

  @Test
  void sendsOneEmailForAnEventThatArrivesTwice() throws Exception {
    receive("order.placed.v1", Instant.now());
    var event = message("order.cancelled.v1", orderId, Instant.now());
    inbox.receive(consumer, event);
    inbox.receive(consumer, event);

    sender.sendDue();
    sender.sendDue();

    assertThat(mail.next(email).getText()).contains("Why");
    assertThat(mail.isEmpty(email)).isTrue();
  }

  @Test
  void oldEventsCauseNoEmailsButTellWhoTheCustomerIs() throws Exception {
    var longAgo = Instant.now().minus(Duration.ofHours(25));
    receive("order.placed.v1", longAgo);
    receive("order.confirmed.v1", longAgo);
    receive("shipment.delivered.v1", Instant.now());

    sender.sendDue();

    assertThat(mail.next(email).getSubject()).isEqualTo("Your order was delivered");
    assertThat(mail.isEmpty(email)).isTrue();
  }

  @Test
  void triesAgainInTheRightOrder() throws Exception {
    receive("order.placed.v1", Instant.now());
    receive("order.confirmed.v1", Instant.now());
    mail.setBroken(true);
    sender.sendDue();

    var failed = find(null).getFirst();
    assertThat(failed.state()).isEqualTo(State.PENDING);
    assertThat(failed.attempts()).isEqualTo(1);
    assertThat(failed.lastProblem()).isEqualTo("MailSendException");
    assertThat(failed.nextAttemptAt()).isAfter(Instant.now().plusSeconds(50));

    // The next email about the same order must not overtake the one that waits.
    mail.setBroken(false);
    receive("shipment.delivered.v1", Instant.now());
    sender.sendDue();
    assertThat(mail.isEmpty(email)).isTrue();

    makeDue();
    sender.sendDue();
    assertThat(mail.next(email).getSubject()).isEqualTo("We received your order");
    assertThat(mail.next(email).getSubject()).isEqualTo("Your order was delivered");
    assertThat(find(State.SENT)).hasSize(2).allMatch(sent -> sent.lastProblem() == null);
  }

  @Test
  void waitsForTheEventThatTellsWhoTheCustomerIs() throws Exception {
    receive("shipment.delivered.v1", Instant.now());
    sender.sendDue();
    assertThat(find(State.PENDING)).hasSize(1);

    receive("order.placed.v1", Instant.now());
    makeDue();
    sender.sendDue();

    assertThat(mail.next(email).getSubject()).isEqualTo("Your order was delivered");
  }

  @Test
  void doesNotAskABrokenMailServerForEveryEmail() {
    for (int i = 0; i < 5; i++) {
      receive("order.confirmed.v1", UUID.randomUUID(), Instant.now());
    }
    mail.setBroken(true);

    sender.sendDue();

    assertThat(
            jdbc.sql("SELECT sum(attempts) FROM notifications.notification")
                .query(Integer.class)
                .single())
        .isEqualTo(3);
  }

  @Test
  void givesUpAfterADayUntilAManagerSendsItAgain() throws Exception {
    receive("order.placed.v1", Instant.now());
    receive("order.confirmed.v1", Instant.now());
    jdbc.sql("UPDATE notifications.notification SET pending_since = now() - interval '25 hours'")
        .update();
    mail.setBroken(true);
    sender.sendDue();
    var failed = find(State.FAILED).getFirst();
    assertThat(failed.nextAttemptAt()).isNull();
    assertThat(measurements.measurements())
        .extracting(found -> found.tags().toString(), found -> found.source().get().longValue())
        .containsExactly(tuple("[tag(state=PENDING)]", 0L), tuple("[tag(state=FAILED)]", 1L));

    mail.setBroken(false);
    sender.sendDue();
    assertThat(mail.isEmpty(email)).isTrue();

    String path = "/api/v1/notifications/" + failed.id() + "/send-again";
    assertThat(call(HttpMethod.POST, path)).hasStatusOk();
    sender.sendDue();
    assertThat(mail.next(email).getSubject()).isEqualTo("We received your order");
    assertThat(audit.find(null, failed.id().toString(), Long.MAX_VALUE))
        .extracting(AuditEntry::action)
        .containsExactly("email.sent-again");
    assertThat(call(HttpMethod.POST, path.replace(failed.id().toString(), orderId.toString())))
        .hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void twoServersNeverSendTheSameEmail() throws Exception {
    receive("order.placed.v1", Instant.now());
    for (int i = 0; i < 20; i++) {
      receive("payment.refunded.v1", Instant.now());
    }
    var together = new CyclicBarrier(2);
    try (var threads = Executors.newFixedThreadPool(2)) {
      for (int i = 0; i < 2; i++) {
        threads.submit(() -> {
          together.await();
          sender.sendDue();
          return null;
        });
      }
    }
    sender.sendDue();

    for (int i = 0; i < 20; i++) {
      mail.next(email);
    }
    assertThat(mail.isEmpty(email)).isTrue();
    assertThat(find(State.SENT)).hasSize(20).allMatch(sent -> sent.attempts() == 1);
  }

  @Test
  void skipsAnEmailThatAnotherServerHasJustTaken() throws Exception {
    receive("order.placed.v1", Instant.now());
    receive("order.confirmed.v1", Instant.now());

    try (var otherServer = Executors.newSingleThreadExecutor()) {
      transaction.executeWithoutResult(status -> {
        assertThat(notifications.lockNextDue()).isPresent();
        assertThat(otherServer.submit(sender::sendDue)).succeedsWithin(Duration.ofSeconds(10));
        assertThat(mail.isEmpty(email)).isTrue();
      });
    }

    sender.sendDue();
    assertThat(mail.next(email).getSubject()).isEqualTo("We received your order");
  }

  @Test
  void waitsWhileTheIdentityServiceIsDown() throws Exception {
    receive("order.placed.v1", Instant.now());
    receive("order.confirmed.v1", Instant.now());
    services.setBroken(true);
    sender.sendDue();
    assertThat(find(State.PENDING)).hasSize(1);

    services.setBroken(false);
    makeDue();
    sender.sendDue();

    assertThat(mail.next(email).getSubject()).isEqualTo("We received your order");
  }

  @Test
  void signsInOnceAndAgainWhenItsTokenStopsWorking() throws Exception {
    receive("order.placed.v1", Instant.now());
    for (int i = 0; i < 3; i++) {
      receive("payment.refunded.v1", Instant.now());
    }
    int before = services.signIns();
    sender.sendDue();
    assertThat(services.signIns())
        .as("one for each service it asks")
        .isLessThanOrEqualTo(before + 2);

    services.setRejectingTokens(true);
    receive("shipment.delivered.v1", Instant.now());
    sender.sendDue();
    services.setRejectingTokens(false);
    makeDue();
    before = services.signIns();
    sender.sendDue();

    assertThat(services.signIns()).isEqualTo(before + 1);
    assertThat(find(State.SENT)).hasSize(4);
  }

  @Test
  void anEmailThatWasAlreadyMovedFromTheCoreIsNotAddedAgain() {
    receive("order.placed.v1", Instant.now());
    var event = message("order.confirmed.v1", orderId, Instant.now());
    var id = UUID.fromString(new String(event.headers().lastHeader("ce_id").value(), UTF_8));
    notifications.add(id, orderId, NotificationType.ORDER_CONFIRMED, null);

    inbox.receive(consumer, event);

    assertThat(find(null)).hasSize(1);
  }

  @Test
  void managersSeeTheEmailsOfAnOrder() {
    receive("order.placed.v1", Instant.now());
    receive("order.confirmed.v1", Instant.now());
    receive("order.confirmed.v1", UUID.randomUUID(), Instant.now());

    var found = call(HttpMethod.GET, "/api/v1/notifications?state=PENDING&orderId=" + orderId);

    assertThat(found).hasStatusOk();
    assertThat(found).bodyText().contains("ORDER_CONFIRMED", "\"totalItems\":1");
    assertThat(found).bodyText().doesNotContain(email);
  }

  private void receive(String type, Instant time) {
    receive(type, orderId, time);
  }

  private void receive(String type, UUID order, Instant time) {
    inbox.receive(consumer, message(type, order, time));
  }

  private ConsumerRecord<String, String> message(String type, UUID order, Instant time) {
    var contract = Contracts.event(type);
    String content =
        contract
            .get("content")
            .toString()
            .replace(contract.at("/content/orderId").asString(), order.toString());
    if (contract.at("/content").has("customerId")) {
      content = content.replace(contract.at("/content/customerId").asString(), customer.toString());
    }
    var message =
        new ConsumerRecord<>(contract.get("topic").asString(), 0, 0, order.toString(), content);
    message.headers().add("ce_id", UUID.randomUUID().toString().getBytes(UTF_8));
    message.headers().add("ce_type", type.getBytes(UTF_8));
    message.headers().add("ce_time", time.toString().getBytes(UTF_8));
    return message;
  }

  private void makeDue() {
    jdbc.sql(
            """
            UPDATE notifications.notification SET next_attempt_at = now()
            WHERE next_attempt_at IS NOT NULL
            """)
        .update();
  }

  private List<Notification> find(State state) {
    return service.find(orderId, state, 0, 100).items();
  }

  private MvcTestResult call(HttpMethod method, String path) {
    return mvc.method(method)
        .uri(path)
        .with(
            user(UUID.randomUUID().toString())
                .authorities(new SimpleGrantedAuthority("orders:manage")))
        .exchange();
  }
}
