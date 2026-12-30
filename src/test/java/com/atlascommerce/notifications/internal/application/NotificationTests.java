package com.atlascommerce.notifications.internal.application;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.FakeMailSender;
import com.atlascommerce.TestcontainersConfiguration;
import com.atlascommerce.fulfillment.DeliveryAddress;
import com.atlascommerce.fulfillment.ShipmentEvent;
import com.atlascommerce.fulfillment.ShipmentItem;
import com.atlascommerce.fulfillment.ShipmentRequest;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.fulfillment.internal.application.WarehouseWork;
import com.atlascommerce.identity.internal.application.UserService;
import com.atlascommerce.notifications.internal.domain.Notification;
import com.atlascommerce.notifications.internal.domain.Notification.State;
import com.atlascommerce.notifications.internal.persistence.NotificationRepository;
import com.atlascommerce.orders.OrderEvent;
import com.atlascommerce.payments.PaymentEvent;
import com.atlascommerce.platform.AuditEntry;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.DomainEvent;
import com.atlascommerce.platform.EventInbox;
import com.atlascommerce.platform.Money;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** From an event to the inbox of the customer, also while the mail server is down. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class NotificationTests {

  @Autowired private NotificationConsumer consumer;
  @Autowired private NotificationSender sender;
  @Autowired private NotificationService service;
  @Autowired private NotificationRepository notifications;
  @Autowired private TransactionTemplate transaction;
  @Autowired private EventInbox inbox;
  @Autowired private UserService users;
  @Autowired private Shipments shipments;
  @Autowired private WarehouseWork warehouse;
  @Autowired private FakeMailSender mail;
  @Autowired private MockMvcTester mvc;
  @Autowired private AuditLog audit;
  @Autowired private JdbcClient jdbc;
  @Autowired private JsonMapper json;

  private final UUID orderId = UUID.randomUUID();
  private final String email = "user-" + UUID.randomUUID() + "@example.com";
  private UUID customer;

  @BeforeEach
  void startWithOneCustomer() {
    jdbc.sql("DELETE FROM notifications.notification").update();
    customer = users.register(email, "correct horse battery").id();
  }

  @AfterEach
  void repairTheMailServer() {
    mail.setBroken(false);
  }

  @Test
  void followsTheOrderToTheCustomer() throws Exception {
    receive(placed(), Instant.now());
    receive(new OrderEvent.Confirmed(orderId, customer), Instant.now());
    sender.sendDue();
    var confirmed = mail.next(email);
    assertThat(confirmed.getSubject()).isEqualTo("We received your order");
    assertThat(confirmed.getText()).contains(orderId.toString());

    UUID parcel = ship();
    receive(new ShipmentEvent.Shipped(orderId, parcel), Instant.now());
    sender.sendDue();
    assertThat(mail.next(email).getText()).contains("DHL", "TRACK-1");

    warehouse.failDelivery(parcel, "Nobody was home.");
    receive(new ShipmentEvent.DeliveryFailed(orderId, parcel), Instant.now());
    receive(new PaymentEvent.Refunded(orderId, UUID.randomUUID(), total()), Instant.now());
    sender.sendDue();
    assertThat(mail.next(email).getText()).contains("Nobody was home.");
    assertThat(mail.next(email).getText()).contains("40.00 USD");
    assertThat(mail.isEmpty(email)).isTrue();
  }

  @Test
  void sendsOneEmailForAnEventThatArrivesTwice() throws Exception {
    receive(placed(), Instant.now());
    var event = message(new OrderEvent.Cancelled(orderId, customer, "Too late."), Instant.now());
    inbox.receive(consumer, event);
    inbox.receive(consumer, event);

    sender.sendDue();
    sender.sendDue();

    assertThat(mail.next(email).getText()).contains("Too late.");
    assertThat(mail.isEmpty(email)).isTrue();
  }

  @Test
  void oldEventsCauseNoEmailsButTellWhoTheCustomerIs() throws Exception {
    var beforeTheUpgrade = Instant.parse("2026-01-01T10:00:00Z");
    receive(placed(), beforeTheUpgrade);
    receive(new OrderEvent.Confirmed(orderId, customer), beforeTheUpgrade);
    receive(new ShipmentEvent.Delivered(orderId, UUID.randomUUID()), Instant.now());

    sender.sendDue();

    assertThat(mail.next(email).getSubject()).isEqualTo("Your order was delivered");
    assertThat(mail.isEmpty(email)).isTrue();
  }

  @Test
  void triesAgainInTheRightOrder() throws Exception {
    receive(placed(), Instant.now());
    receive(new OrderEvent.Confirmed(orderId, customer), Instant.now());
    mail.setBroken(true);
    sender.sendDue();

    var failed = find(null).getFirst();
    assertThat(failed.state()).isEqualTo(State.PENDING);
    assertThat(failed.attempts()).isEqualTo(1);
    assertThat(failed.lastProblem()).isEqualTo("MailSendException");
    assertThat(failed.nextAttemptAt()).isAfter(Instant.now().plusSeconds(50));

    // The next email about the same order must not overtake the one that waits.
    mail.setBroken(false);
    receive(new ShipmentEvent.Delivered(orderId, UUID.randomUUID()), Instant.now());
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
    receive(new ShipmentEvent.Delivered(orderId, UUID.randomUUID()), Instant.now());
    sender.sendDue();
    assertThat(find(State.PENDING)).hasSize(1);

    receive(placed(), Instant.now());
    makeDue();
    sender.sendDue();

    assertThat(mail.next(email).getSubject()).isEqualTo("Your order was delivered");
  }

  @Test
  void doesNotAskABrokenMailServerForEveryEmail() {
    for (int i = 0; i < 5; i++) {
      receive(new OrderEvent.Confirmed(UUID.randomUUID(), customer), Instant.now());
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
    receive(placed(), Instant.now());
    receive(new OrderEvent.Confirmed(orderId, customer), Instant.now());
    jdbc.sql("UPDATE notifications.notification SET pending_since = now() - interval '25 hours'")
        .update();
    mail.setBroken(true);
    sender.sendDue();
    var failed = find(State.FAILED).getFirst();
    assertThat(failed.nextAttemptAt()).isNull();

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
    receive(placed(), Instant.now());
    for (int i = 0; i < 20; i++) {
      receive(new PaymentEvent.Refunded(orderId, UUID.randomUUID(), total()), Instant.now());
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
    receive(placed(), Instant.now());
    receive(new OrderEvent.Confirmed(orderId, customer), Instant.now());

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
  void managersSeeTheEmailsOfAnOrder() {
    receive(placed(), Instant.now());
    receive(new OrderEvent.Confirmed(orderId, customer), Instant.now());
    receive(new OrderEvent.Confirmed(UUID.randomUUID(), customer), Instant.now());

    var found = call(HttpMethod.GET, "/api/v1/notifications?state=PENDING&orderId=" + orderId);

    assertThat(found).hasStatusOk();
    assertThat(found).bodyText().contains("ORDER_CONFIRMED", "\"totalItems\":1");
    assertThat(found).bodyText().doesNotContain(email);
  }

  private OrderEvent.Placed placed() {
    var line = new OrderEvent.Placed.Line("SKU-1", "Shirt", 2, total());
    return new OrderEvent.Placed(orderId, customer, List.of(line), total());
  }

  private static Money total() {
    return Money.usd(new BigDecimal("40.00"));
  }

  private void receive(DomainEvent event, Instant time) {
    inbox.receive(consumer, message(event, time));
  }

  private ConsumerRecord<String, String> message(DomainEvent event, Instant time) {
    var message =
        new ConsumerRecord<>(
            event.topic(), 0, 0, event.key().toString(), json.writeValueAsString(event));
    message.headers().add("ce_id", UUID.randomUUID().toString().getBytes(UTF_8));
    message.headers().add("ce_type", event.type().getBytes(UTF_8));
    message.headers().add("ce_time", time.toString().getBytes(UTF_8));
    return message;
  }

  private UUID ship() {
    shipments.request(
        new ShipmentRequest(
            orderId,
            UUID.randomUUID(),
            List.of(new ShipmentItem("SKU-1", "Shirt", 2)),
            new DeliveryAddress("Ana Diaz", "1 Main St", null, "Austin", "TX", "78701", "US")));
    UUID id =
        jdbc.sql("SELECT id FROM fulfillment.shipment WHERE order_id = ?")
            .param(orderId)
            .query(UUID.class)
            .single();
    warehouse.startPicking(id, UUID.randomUUID());
    warehouse.pack(id);
    shipments.release(orderId);
    warehouse.ship(id, "DHL", "TRACK-1");
    return id;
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
