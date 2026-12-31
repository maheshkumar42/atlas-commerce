package com.atlascommerce.fulfillment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.FulfillmentServiceTestConfiguration;
import com.atlascommerce.platform.AuditEntry;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.ConflictException;
import com.jayway.jsonpath.JsonPath;
import java.io.UnsupportedEncodingException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(FulfillmentServiceTestConfiguration.class)
class ShipmentApiTests {

  private static final String SHIP = "{\"carrier\": \"DHL\", \"trackingNumber\": \"TRACK-1\"}";

  @Autowired private MockMvcTester mvc;
  @Autowired private Shipments shipments;
  @Autowired private JdbcClient jdbc;
  @Autowired private AuditLog audit;

  private final UUID orderId = UUID.randomUUID();
  private final UUID warehouseId = UUID.randomUUID();
  private final UUID picker = UUID.randomUUID();

  @Test
  void sendsAParcelStepByStep() {
    String id = request();
    assertThat(step(id, "pack")).hasStatus(HttpStatus.CONFLICT);

    for (int repeat = 0; repeat < 2; repeat++) {
      assertThat(step(id, "pick")).hasStatusOk();
    }
    for (int repeat = 0; repeat < 2; repeat++) {
      assertThat(step(id, "pack")).hasStatusOk();
    }
    assertThat(post(picker, id, "ship", SHIP)).hasStatus(HttpStatus.CONFLICT);
    shipments.release(orderId);
    shipments.release(orderId);
    for (int repeat = 0; repeat < 2; repeat++) {
      assertThat(post(picker, id, "ship", SHIP)).hasStatusOk();
    }
    shipments.release(orderId);
    assertThat(post(picker, id, "ship", SHIP.replace("TRACK-1", "TRACK-2")))
        .hasStatus(HttpStatus.CONFLICT);
    assertThat(post(picker, id, "notes", "{\"note\": \"We try again tomorrow.\"}")).hasStatusOk();
    for (int repeat = 0; repeat < 2; repeat++) {
      assertThat(step(id, "deliver")).hasStatusOk();
    }
    assertThat(post(picker, id, "fail", "{\"reason\": \"Lost\"}")).hasStatus(HttpStatus.CONFLICT);

    assertThat(shipments.find(orderId).orElseThrow().updates())
        .extracting(update -> update.state() + " " + update.note())
        .containsExactly(
            "REQUESTED null",
            "PICKING null",
            "PACKED null",
            "READY_TO_SHIP null",
            "SHIPPED null",
            "SHIPPED We try again tomorrow.",
            "DELIVERED null");
    assertThat(events())
        .containsExactly("shipment.packed.v1", "shipment.shipped.v1", "shipment.delivered.v1");
    assertThat(audit.find(null, id, Long.MAX_VALUE).reversed())
        .extracting(AuditEntry::action)
        .containsExactly(
            "shipment.picking",
            "shipment.packed",
            "shipment.shipped",
            "shipment.noted",
            "shipment.delivered");
  }

  @Test
  void aParcelThatDoesNotArriveTellsWhy() {
    String id = request();
    step(id, "pick");
    step(id, "pack");
    shipments.release(orderId);
    assertThat(post(picker, id, "fail", "{\"reason\": \"Lost\"}"))
        .as("not on its way yet")
        .hasStatus(HttpStatus.CONFLICT);
    post(picker, id, "ship", SHIP);

    for (int repeat = 0; repeat < 2; repeat++) {
      assertThat(post(picker, id, "fail", "{\"reason\": \"Lost\"}")).hasStatusOk();
    }

    assertThat(this.<String>read(list("/" + id), "$.state")).isEqualTo("DELIVERY_FAILED");
    assertThat(shipments.find(orderId).orElseThrow().updates().getLast().note()).isEqualTo("Lost");
    assertThat(events())
        .containsExactly(
            "shipment.packed.v1", "shipment.shipped.v1", "shipment.delivery-failed.v1");
    assertThat(step(id, "deliver")).hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void onlyOnePersonPicksAParcel() throws Exception {
    String id = request();
    var together = new CyclicBarrier(2);

    try (var threads = Executors.newFixedThreadPool(2)) {
      List<Future<Integer>> results =
          List.of(UUID.randomUUID(), UUID.randomUUID()).stream()
              .map(person ->
                  threads.submit(() -> {
                    together.await();
                    return post(person, id, "pick", "").getResponse().getStatus();
                  }))
              .toList();

      assertThat(List.of(results.getFirst().get(), results.getLast().get()))
          .containsExactlyInAnyOrder(200, 409);
    }
  }

  @Test
  void requestingTwiceCreatesOneShipment() {
    String id = request();

    assertThat(request()).isEqualTo(id);
  }

  @Test
  void aRequestAfterTheCancellationHasNoEffect() {
    shipments.cancel(orderId);
    shipments.cancel(orderId);

    String id = request();

    assertThat(shipments.find(orderId).orElseThrow().state()).isEqualTo("CANCELLED");
    assertThat(step(id, "pick")).hasStatus(HttpStatus.CONFLICT);
  }

  @RepeatedTest(5)
  void cancellingWinsAgainstARequestAtTheSameMoment() throws Exception {
    var together = new CyclicBarrier(2);
    try (var threads = Executors.newFixedThreadPool(2)) {
      var requested =
          threads.submit(() -> {
            together.await();
            return request();
          });
      together.await();
      shipments.cancel(orderId);
      requested.get();
    }

    assertThat(shipments.find(orderId).orElseThrow().state()).isEqualTo("CANCELLED");
  }

  @Test
  void aReleasedParcelCannotBeCancelled() {
    String id = request();
    step(id, "pick");
    step(id, "pack");
    shipments.release(orderId);

    assertThatExceptionOfType(ConflictException.class).isThrownBy(() -> shipments.cancel(orderId));
  }

  @Test
  void showsTheWorkOfAWarehouse() {
    String id = request();

    var waiting = list("?state=REQUESTED&warehouseId=" + warehouseId);
    assertThat(this.<List<String>>read(waiting, "$.items[*].id")).containsExactly(id);
    assertThat(waiting).bodyText().doesNotContain("Ana", "Main St");
    assertThat(this.<List<String>>read(list("?warehouseId=" + warehouseId), "$.items[*].id"))
        .containsExactly(id);
    assertThat(
            this.<List<String>>read(
                list("?state=PACKED&warehouseId=" + warehouseId), "$.items[*].id"))
        .isEmpty();
    assertThat(list("?state=REQUESTED")).hasStatusOk();
    assertThat(list("")).hasStatusOk();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "{\"carrier\": \"\", \"trackingNumber\": \"TRACK-1\"}",
        "{\"carrier\": \"DHL\"}",
        "{\"carrier\": \"DHL\", \"trackingNumber\": \"<script>\"}",
      })
  void checksTheTrackingNumber(String body) {
    assertThat(post(picker, UUID.randomUUID().toString(), "ship", body))
        .hasStatus(HttpStatus.BAD_REQUEST);
  }

  private String request() {
    shipments.request(
        new ShipmentRequest(
            orderId,
            warehouseId,
            List.of(new ShipmentItem("SKU-1", "Shirt", 2)),
            new DeliveryAddress("Ana Diaz", "1 Main St", null, "Austin", "TX", "78701", "US")));
    return jdbc.sql("SELECT id::text FROM fulfillment.shipment WHERE order_id = ?")
        .param(orderId)
        .query(String.class)
        .single();
  }

  private MvcTestResult step(String id, String action) {
    return post(picker, id, action, "");
  }

  private MvcTestResult post(UUID person, String id, String action, String body) {
    return mvc.post()
        .uri("/api/v1/shipments/" + id + "/" + action)
        .with(user(person.toString()).authorities(new SimpleGrantedAuthority("shipments:manage")))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private MvcTestResult list(String query) {
    return mvc.get()
        .uri("/api/v1/shipments" + query)
        .with(user(picker.toString()).authorities(new SimpleGrantedAuthority("shipments:manage")))
        .exchange();
  }

  private <T> T read(MvcTestResult result, String path) {
    try {
      return JsonPath.read(result.getResponse().getContentAsString(), path);
    } catch (UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }

  private List<String> events() {
    return jdbc.sql("SELECT type FROM platform.outbox_event WHERE key = ? ORDER BY position")
        .param(orderId.toString())
        .query(String.class)
        .list();
  }
}
