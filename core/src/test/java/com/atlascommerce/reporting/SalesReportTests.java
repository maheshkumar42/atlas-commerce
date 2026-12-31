package com.atlascommerce.reporting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

import com.atlascommerce.Contracts;
import com.atlascommerce.TestcontainersConfiguration;
import com.atlascommerce.orders.OrderEvent;
import com.atlascommerce.platform.DomainEvent;
import com.atlascommerce.platform.Money;
import com.atlascommerce.platform.ReadModel;
import com.atlascommerce.platform.ReceivedEvent;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@WithMockUser(authorities = "reports:read")
@Transactional
class SalesReportTests {

  private static final String DAY = "2026-12-01";
  private static final UUID CUSTOMER = UUID.randomUUID();

  /** Comes from another service. The content is an example from the folder "contracts". */
  private record Payment(String type, UUID orderId, Money amount) implements DomainEvent {

    @Override
    public String topic() {
      return Contracts.event(type).get("topic").asString();
    }

    @Override
    public UUID key() {
      return orderId;
    }

    String content() {
      var example = Contracts.event(type).get("content");
      return example
          .toString()
          .replace(example.get("orderId").asString(), orderId.toString())
          .replace(example.at("/amount/amount").asString(), amount.amount().toString());
    }
  }

  /** Also comes from another service. */
  private record Shipment(String type, UUID orderId) implements DomainEvent {

    @Override
    public String topic() {
      return Contracts.event(type).get("topic").asString();
    }

    @Override
    public UUID key() {
      return orderId;
    }

    String content() {
      var example = Contracts.event(type).get("content");
      return example.toString().replace(example.get("orderId").asString(), orderId.toString());
    }
  }

  @Autowired private MockMvcTester mvc;
  @Autowired private ReadModel sales;
  @Autowired private JsonMapper json;

  @BeforeEach
  void startWithoutSales() {
    sales.clear();
  }

  @Test
  void addsUpTheOrdersOfEachDay() {
    var confirmed = placed("2026-12-01T00:00:00Z", "SKU-1", 2, "20.00");
    handle(new OrderEvent.Confirmed(confirmed, CUSTOMER));
    handle(new Payment("payment.captured.v1", confirmed, usd("40.00")));
    handle(new Payment("payment.refunded.v1", confirmed, usd("5.00")));
    handle(new Payment("payment.refunded.v1", confirmed, usd("2.50")));
    handle(
        new OrderEvent.Rejected(
            placed("2026-12-01T12:00:00Z", "SKU-1", 1, "1.00"), CUSTOMER, "Why"));
    handle(
        new OrderEvent.Cancelled(
            placed("2026-12-01T23:59:59.999Z", "SKU-1", 1, "1.00"), CUSTOMER, "Why"));
    placed("2026-12-02T00:00:00Z", "SKU-1", 1, "3.00");
    placed("2026-11-30T23:59:59Z", "SKU-1", 1, "3.00");

    assertThat(get("/sales?from=2026-12-01&to=2026-12-02"))
        .isEqualTo(
            """
            [{"day":"2026-12-02","orders":1,"confirmed":0,"cancelled":0,"rejected":0,\
            "confirmedTotal":0.00,"captured":0.00,"refunded":0.00},\
            {"day":"2026-12-01","orders":3,"confirmed":1,"cancelled":1,"rejected":1,\
            "confirmedTotal":40.00,"captured":40.00,"refunded":7.50}]\
            """);
  }

  /** Also those that it does not need, because they arrive too. */
  @Test
  void understandsEveryEventInTheContracts() {
    var time = Instant.parse(DAY + "T10:00:00Z");
    for (String type : Contracts.eventTypes()) {
      String content = Contracts.event(type).get("content").toString();
      assertThatCode(() -> sales.handle(new ReceivedEvent(UUID.randomUUID(), type, time, content)))
          .as(type)
          .doesNotThrowAnyException();
    }
  }

  @Test
  void theOrderOfTheEventsDoesNotMatter() {
    var id = UUID.randomUUID();
    var events =
        List.<DomainEvent>of(
            placedEvent(id, "SKU-1", 2, "20.00"),
            new OrderEvent.Confirmed(id, CUSTOMER),
            new OrderEvent.Cancelled(id, CUSTOMER, "Why"),
            new Payment("payment.captured.v1", id, usd("40.00")),
            new Payment("payment.refunded.v1", id, usd("40.00")));

    for (List<DomainEvent> order : permutations(events)) {
      sales.clear();
      order.forEach(this::handle);

      assertThat(get("/sales?from=2026-12-01&to=2026-12-01"))
          .as(order.toString())
          .isEqualTo(
              """
              [{"day":"2026-12-01","orders":1,"confirmed":0,"cancelled":1,"rejected":0,\
              "confirmedTotal":0.00,"captured":40.00,"refunded":40.00}]\
              """);
    }
  }

  @Test
  void showsWhatSellsBest() {
    confirm(placed("2026-12-01T10:00:00Z", "SKU-1", 2, "20.00"));
    confirm(placed("2026-12-01T11:00:00Z", "SKU-2", 5, "1.50"));
    confirm(placed("2026-12-01T12:00:00Z", "SKU-1", 1, "10.00"));
    placed("2026-12-01T12:00:00Z", "SKU-1", 50, "10.00");
    confirm(placed("2026-12-02T00:00:00Z", "SKU-3", 50, "10.00"));

    assertThat(get("/best-sellers?from=2026-12-01&to=2026-12-01"))
        .isEqualTo(
            """
            [{"sku":"SKU-2","name":"Name of SKU-2","quantity":5,"sales":7.50},\
            {"sku":"SKU-1","name":"Name of SKU-1","quantity":3,"sales":50.00}]\
            """);
  }

  @Test
  void showsHowManyPaymentsFail() {
    var id = UUID.randomUUID();
    for (int i = 0; i < 2; i++) {
      handle(new Payment("payment.authorized.v1", id, usd("40.00")));
    }
    handle(new Payment("payment.declined.v1", id, usd("40.00")));
    handle(new Payment("payment.capture-failed.v1", id, usd("40.00")));
    handle(
        new Payment("payment.capture-failed.v1", id, usd("40.00")),
        Instant.parse("2026-12-02T00:00:00Z"));

    assertThat(get("/payments?from=2026-12-01&to=2026-12-02"))
        .isEqualTo(
            """
            [{"day":"2026-12-02","authorized":0,"declined":0,"captureRefused":1,\
            "declinedPercent":0.0},\
            {"day":"2026-12-01","authorized":2,"declined":1,"captureRefused":1,\
            "declinedPercent":33.3}]\
            """);
    assertThat(get("/payments?from=2026-12-03&to=2026-12-03")).isEqualTo("[]");

    sales.clear();
    assertThat(get("/payments?from=2026-12-01&to=2026-12-02")).isEqualTo("[]");
  }

  @Test
  void showsHowFastParcelsArrive() {
    ship("2026-12-01T12:00:00Z", "2026-12-03T12:00:00Z");
    ship("2026-12-01T14:00:00Z", "2026-12-02T14:00:00Z");
    // One slow parcel does not change the median much.
    var slow = ship("2026-12-09T10:00:00Z", null);
    handle(new Shipment("shipment.delivery-failed.v1", slow));
    confirm(placed("2026-12-01T10:00:00Z", "SKU-1", 1, "1.00"));
    placed("2026-12-01T10:00:00Z", "SKU-1", 1, "1.00");
    confirm(placed("2026-12-02T10:00:00Z", "SKU-1", 1, "1.00"));

    assertThat(get("/shipping?from=2026-12-01&to=2026-12-02"))
        .isEqualTo(
            """
            [{"day":"2026-12-02","orders":1,"shipped":0,"delivered":0,"failed":0,\
            "hoursToShip":null,"hoursToDeliver":null},\
            {"day":"2026-12-01","orders":4,"shipped":3,"delivered":2,"failed":1,\
            "hoursToShip":4.0,"hoursToDeliver":36.0}]\
            """);
  }

  /** The order was placed and confirmed at 10:00 on December 1. */
  private UUID ship(String shipped, String delivered) {
    var id = placed("2026-12-01T10:00:00Z", "SKU-1", 1, "1.00");
    // The events of the shipment can arrive before the confirmation.
    handle(new Shipment("shipment.shipped.v1", id), Instant.parse(shipped));
    if (delivered != null) {
      handle(new Shipment("shipment.delivered.v1", id), Instant.parse(delivered));
    }
    confirm(id);
    return id;
  }

  @Test
  void checksThePeriod() {
    assertThat(get("/sales")).isEqualTo("[]");
    assertThat(mvc.get().uri("/api/v1/reports/sales?from=2026-01-01&to=2027-01-01")).hasStatusOk();
    assertThat(mvc.get().uri("/api/v1/reports/sales?from=2026-01-01&to=2027-01-02")).hasStatus(400);
    assertThat(mvc.get().uri("/api/v1/reports/sales?from=2026-01-02&to=2026-01-01")).hasStatus(400);
    assertThat(mvc.get().uri("/api/v1/reports/sales?from=yesterday")).hasStatus(400);
  }

  private UUID placed(String time, String sku, int quantity, String price) {
    var id = UUID.randomUUID();
    handle(placedEvent(id, sku, quantity, price), Instant.parse(time));
    return id;
  }

  private void confirm(UUID orderId) {
    handle(new OrderEvent.Confirmed(orderId, CUSTOMER));
  }

  private static OrderEvent.Placed placedEvent(UUID id, String sku, int quantity, String price) {
    var line = new OrderEvent.Placed.Line(sku, "Name of " + sku, quantity, usd(price));
    return new OrderEvent.Placed(id, CUSTOMER, List.of(line), usd(price).times(quantity));
  }

  private void handle(DomainEvent event) {
    handle(event, Instant.parse(DAY + "T10:00:00Z"));
  }

  private void handle(DomainEvent event, Instant time) {
    String content =
        switch (event) {
          case Payment payment -> payment.content();
          case Shipment shipment -> shipment.content();
          default -> json.writeValueAsString(event);
        };
    sales.handle(new ReceivedEvent(UUID.randomUUID(), event.type(), time, content));
  }

  private String get(String path) {
    var response = mvc.get().uri("/api/v1/reports" + path).exchange();
    assertThat(response).hasStatusOk();
    return new String(response.getResponse().getContentAsByteArray());
  }

  private static Money usd(String amount) {
    return Money.usd(new BigDecimal(amount));
  }

  private static <T> List<List<T>> permutations(List<T> items) {
    if (items.isEmpty()) {
      return List.of(List.of());
    }
    var all = new ArrayList<List<T>>();
    for (T first : items) {
      var others = new ArrayList<>(items);
      others.remove(first);
      for (List<T> rest : permutations(others)) {
        var permutation = new ArrayList<T>(List.of(first));
        permutation.addAll(rest);
        all.add(permutation);
      }
    }
    return all;
  }
}
