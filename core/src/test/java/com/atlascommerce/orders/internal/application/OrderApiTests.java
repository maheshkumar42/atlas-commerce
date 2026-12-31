package com.atlascommerce.orders.internal.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.FakeCatalogService;
import com.atlascommerce.FakeFulfillmentService;
import com.atlascommerce.FakeInventoryService;
import com.atlascommerce.FakePaymentService;
import com.atlascommerce.TestcontainersConfiguration;
import com.atlascommerce.cart.ShoppingCarts;
import com.atlascommerce.fulfillment.Shipments;
import com.atlascommerce.inventory.StockReservations;
import com.atlascommerce.orders.internal.domain.Address;
import com.atlascommerce.orders.internal.domain.OrderState;
import com.atlascommerce.orders.internal.persistence.OrderRepository;
import com.atlascommerce.payments.PaymentStatus;
import com.atlascommerce.payments.Payments;
import com.atlascommerce.platform.AuditLog;
import com.atlascommerce.platform.Money;
import com.jayway.jsonpath.JsonPath;
import io.micrometer.observation.ObservationRegistry;
import java.io.UnsupportedEncodingException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.AdditionalAnswers;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class OrderApiTests {

  @Autowired private MockMvcTester mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private OrderJobs jobs;
  @Autowired private OrderRepository orders;
  @Autowired private OrderQueries queries;
  @Autowired private ShoppingCarts carts;
  @Autowired private StockReservations stock;
  @Autowired private Payments payments;
  @Autowired private Shipments shipments;
  @Autowired private OrderEvents events;
  @Autowired private AuditLog audit;
  @Autowired private TransactionTemplate transaction;
  @Autowired private OrderSettings settings;
  @Autowired private OrderMeasurements measurements;

  private final UUID customer = UUID.randomUUID();
  private final UUID key = UUID.randomUUID();
  private final String sku = "SKU-" + unique();

  @Test
  void ordersTheCart() {
    fillCart(5, 2);

    var placed = place(key, "49.19");

    assertThat(placed).hasStatus(HttpStatus.CREATED);
    String id = read(placed, "$.id");
    assertThat(placed).hasHeader(HttpHeaders.LOCATION, "/api/v1/orders/" + id);
    assertThat(this.<String>read(placed, "$.state")).isEqualTo("CONFIRMED");
    assertThat(this.<Integer>read(placed, "$.items[0].quantity")).isEqualTo(2);
    assertThat(this.<Double>read(placed, "$.items[0].lineTotal.amount")).isEqualTo(40.0);
    assertThat(this.<Double>read(placed, "$.totals.tax.amount")).isEqualTo(3.2);
    assertThat(this.<Double>read(placed, "$.totals.total.amount")).isEqualTo(49.19);
    assertThat(this.<String>read(placed, "$.shippingAddress.city")).isEqualTo("Austin");
    assertThat(states(placed))
        .containsExactly("CREATED", "INVENTORY_RESERVED", "PAYMENT_AUTHORIZED", "CONFIRMED");
    assertThat(FakePaymentService.moneyOf(id)).isEqualTo("[49.19 HELD]");
    assertThat(reservedUnits()).isEqualTo(2);
    assertThat(cartSize()).isZero();
  }

  @Test
  void publishesWhatHappenedToAnOrder() {
    fillCart(5, 2);
    String id = read(place(key, "49.19"), "$.id");
    cancel(id);
    cancel(id);

    assertThat(events(id))
        .containsExactly("order.placed.v1", "order.confirmed.v1", "order.cancelled.v1");
    assertThat(payload(id, "order.placed.v1"))
        .contains(sku, "\"quantity\":2", "49.19", customer.toString())
        .doesNotContain("Ana", "Main St", "tok_");
    assertThat(payload(id, "order.cancelled.v1")).contains("Cancelled by the customer.");
  }

  @Test
  void publishesOrdersThatFail() {
    fillCart(1, 2);
    String rejected = read(place(key, "49.19"), "$.id");
    assertThat(events(rejected)).containsExactly("order.placed.v1", "order.rejected.v1");

    FakeInventoryService.addStock(sku, 5);
    String declined = read(place(UUID.randomUUID(), "49.19", "tok_declined"), "$.id");
    assertThat(events(declined)).containsExactly("order.placed.v1", "order.cancelled.v1");
  }

  @Test
  void anOrderNeverChangesWhenTheCatalogDoes() {
    fillCart(5, 2);
    String id = read(place(key, "49.19"), "$.id");

    FakeCatalogService.sell(sku, "New", "99.00");

    var order = send(HttpMethod.GET, "/orders/" + id, "");
    assertThat(this.<Double>read(order, "$.items[0].unitPrice.amount")).isEqualTo(20.0);
    assertThat(this.<String>read(order, "$.items[0].name")).isEqualTo("Shirt");
    assertThat(this.<Double>read(order, "$.totals.total.amount")).isEqualTo(49.19);
  }

  @Test
  void repeatingARequestCreatesOnlyOneOrder() throws Exception {
    fillCart(50, 2);

    var results = tenAtTheSameTime(() -> place(key, "49.19"));
    results.add(place(key, "49.19"));

    assertThat(results).allMatch(result -> result.getResponse().getStatus() == 201);
    assertThat(results.stream().map(result -> this.<String>read(result, "$.id")).distinct())
        .hasSize(1);
    assertThat(orderCount()).isEqualTo(1);
    assertThat(reservedUnits()).isEqualTo(2);
    assertThat(FakePaymentService.moneyOf(read(results.getFirst(), "$.id")))
        .containsOnlyOnce("HELD");
  }

  @Test
  void twoTabsCannotOrderTheSameCart() throws Exception {
    fillCart(50, 2);

    var results = tenAtTheSameTime(() -> place(UUID.randomUUID(), "49.19"));

    assertThat(results.stream().map(result -> result.getResponse().getStatus()))
        .containsOnlyOnce(201)
        .containsOnly(201, 409);
    assertThat(reservedUnits()).isEqualTo(2);
  }

  @Test
  void aKeyCannotBeUsedForAnotherOrder() {
    fillCart(5, 2);
    place(key, "49.19");
    fillCart(5, 1);

    assertThat(place(key, "27.59")).hasStatus(HttpStatus.CONFLICT);
    assertThat(orderCount()).isEqualTo(1);
  }

  @Test
  void rejectsATotalTheCustomerDidNotSee() {
    fillCart(5, 2);

    var changed = place(key, "40.00");

    assertThat(changed).hasStatus(HttpStatus.CONFLICT);
    assertThat(this.<Double>read(changed, "$.currentTotal.amount")).isEqualTo(49.19);
    assertThat(orderCount()).isZero();
    assertThat(cartSize()).isEqualTo(1);
  }

  @Test
  void withoutEnoughStockTheOrderIsRejectedAndTheCartIsKept() {
    fillCart(1, 2);

    var rejected = place(key, "49.19");
    assertThat(this.<String>read(rejected, "$.state")).isEqualTo("REJECTED");
    assertThat(reservedUnits()).isZero();
    assertThat(cartSize()).isEqualTo(1);
    assertThat(cancel(read(rejected, "$.id"))).hasStatus(HttpStatus.CONFLICT);

    FakeInventoryService.addStock(sku, 5);
    assertThat(this.<String>read(place(key, "49.19"), "$.state")).isEqualTo("REJECTED");
    assertThat(this.<String>read(place(UUID.randomUUID(), "49.19"), "$.state"))
        .isEqualTo("CONFIRMED");
  }

  @Test
  void refusesCartsAndAddressesThatCannotBeOrdered() {
    assertThat(place(key, "0.00")).hasStatus(HttpStatus.CONFLICT);
    fillCart(5, 2);
    assertThat(send(HttpMethod.POST, "/orders", body("49.19").replace("\"US\"", "\"usa\"")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(send(HttpMethod.POST, "/orders", body("49.19").replace("Austin", " ")))
        .hasStatus(HttpStatus.BAD_REQUEST);
    // A card number must never get further than this.
    assertThat(place(key, "49.19", "4242424242424242")).hasStatus(HttpStatus.BAD_REQUEST);

    FakeCatalogService.stopSelling(sku);
    assertThat(place(key, "49.19")).hasStatus(HttpStatus.CONFLICT);
    assertThat(orderCount()).isZero();
  }

  @Test
  void withoutTheCatalogNobodyOrdersAtAnUnknownPrice() {
    fillCart(5, 2);
    FakeCatalogService.setBroken(sku, true);

    assertThat(place(key, "49.19")).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(orderCount()).isZero();

    FakeCatalogService.setBroken(sku, false);
    String id = read(place(key, "49.19"), "$.id");
    FakeCatalogService.setBroken(sku, true);
    assertThat(this.<String>read(place(key, "49.19"), "$.id")).as("already placed").isEqualTo(id);
    assertThat(cancel(id)).as("needs no prices").hasStatusOk();
  }

  @Test
  void customersNeverReachOrdersOfOthers() {
    fillCart(5, 2);
    String id = read(place(key, "49.19"), "$.id");
    UUID stranger = UUID.randomUUID();

    assertThat(send(stranger, HttpMethod.GET, "/orders/" + id, "")).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(send(stranger, HttpMethod.POST, "/orders/" + id + "/cancel", ""))
        .hasStatus(HttpStatus.NOT_FOUND);
    assertThat(this.<Integer>read(send(stranger, HttpMethod.GET, "/orders", ""), "$.totalItems"))
        .isZero();
    assertThat(state(id)).isEqualTo("CONFIRMED");
  }

  @Test
  void listsTheNewestOrdersFirst() {
    fillCart(5, 2);
    String first = read(place(UUID.randomUUID(), "49.19"), "$.id");
    fillCart(5, 1);
    String second = read(place(UUID.randomUUID(), "27.59"), "$.id");

    var all = send(HttpMethod.GET, "/orders", "");
    assertThat(this.<List<String>>read(all, "$.items[*].id")).containsExactly(second, first);
    var lastPage = send(HttpMethod.GET, "/orders?size=1&page=1", "");
    assertThat(this.<List<String>>read(lastPage, "$.items[*].id")).containsExactly(first);
    assertThat(send(HttpMethod.GET, "/orders?size=101", "")).hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void cancellingGivesTheStockAndMoneyBackOnce() throws Exception {
    fillCart(5, 2);
    String id = read(place(key, "49.19"), "$.id");

    var results = tenAtTheSameTime(() -> cancel(id));

    assertThat(results).allMatch(result -> result.getResponse().getStatus() == 200);
    assertThat(states(cancel(id)))
        .containsExactly(
            "CREATED",
            "INVENTORY_RESERVED",
            "PAYMENT_AUTHORIZED",
            "CONFIRMED",
            "CANCELLING",
            "CANCELLED");
    assertThat(reservedUnits()).isZero();
    assertThat(FakePaymentService.moneyOf(id)).contains("VOIDED").doesNotContain("HELD");
  }

  @Test
  void orderManagersSeeAndCancelEveryOrder() {
    fillCart(5, 2);
    String id = read(place(key, "49.19"), "$.id");

    var confirmed = manage(HttpMethod.GET, "/managed-orders?state=CONFIRMED&size=1", "");
    assertThat(this.<String>read(confirmed, "$.items[0].id")).isEqualTo(id);
    var cancelled =
        manage(
            HttpMethod.POST,
            "/managed-orders/" + id + "/cancel",
            "{\"reason\": \"Looks like fraud\"}");

    assertThat(this.<String>read(cancelled, "$.state")).isEqualTo("CANCELLED");
    assertThat(send(HttpMethod.GET, "/orders/" + id, "")).bodyText().doesNotContain("fraud");
    assertThat(audit.find(null, id, Long.MAX_VALUE))
        .singleElement()
        .satisfies(entry -> assertThat(entry.details()).isEqualTo("Looks like fraud"));
  }

  @Test
  void withADeclinedCardTheCustomerCanTryAgainWithTheSameCart() {
    fillCart(5, 2);

    var declined = place(key, "49.19", "tok_declined");

    assertThat(this.<String>read(declined, "$.state")).isEqualTo("CANCELLED");
    assertThat(this.<List<String>>read(declined, "$.history[*].reason"))
        .contains("The payment was declined.");
    assertThat(reservedUnits()).isZero();
    assertThat(cartSize()).isEqualTo(1);
    assertThat(this.<String>read(place(UUID.randomUUID(), "49.19"), "$.state"))
        .isEqualTo("CONFIRMED");
  }

  @ParameterizedTest
  @ValueSource(strings = {"tok_lost_response", "tok_unavailable"})
  void anUnknownPaymentIsFinishedLaterAndNeverHeldTwice(String token) {
    fillCart(5, 2);

    var placed = place(key, "49.19", token);
    String id = read(placed, "$.id");
    assertThat(this.<String>read(placed, "$.state")).isEqualTo("INVENTORY_RESERVED");
    assertThat(this.<String>read(placed, "$.reservedUntil")).isNotNull();
    jobs.finishOrders();
    assertThat(state(id)).as("too early to ask again").isEqualTo("INVENTORY_RESERVED");

    continueNow(id);

    assertThat(state(id)).isEqualTo("CONFIRMED");
    assertThat(FakePaymentService.moneyOf(id)).containsOnlyOnce("HELD");
    assertThat(cartSize()).isZero();
  }

  @ParameterizedTest
  @CsvSource({
    "tok_lost_response, INVENTORY_RESERVED",
    "tok_unavailable,   INVENTORY_RESERVED",
    "tok_approved,      PAYMENT_AUTHORIZED",
  })
  void givesUpAfterADayAndReturnsEverything(String token, String state) {
    fillCart(5, 2);
    String id = read(place(key, "49.19", token), "$.id");
    update(id, "state = '" + state + "'");
    placedHoursAgo(id, 23);
    assertThat(state(id)).isEqualTo(state);
    placedHoursAgo(id, 25);

    continueNow(id);

    var order = send(HttpMethod.GET, "/orders/" + id, "");
    assertThat(this.<String>read(order, "$.state")).isEqualTo("CANCELLED");
    assertThat(this.<List<String>>read(order, "$.history[*].reason"))
        .contains("We could not finish your order in time.");
    assertThat(FakePaymentService.moneyOf(id)).doesNotContain("HELD");
    assertThat(reservedUnits()).isZero();
    assertThat(events(id)).endsWith("order.cancelled.v1");
  }

  @Test
  void aFinishedOrderIsNeverLate() {
    fillCart(5, 2);
    String id = read(place(key, "49.19"), "$.id");
    placedHoursAgo(id, 1000);

    manage(HttpMethod.POST, "/managed-orders/" + id + "/retry", "");

    assertThat(state(id)).isEqualTo("FULFILLMENT_PENDING");
  }

  @Test
  void customersAndManagersFollowTheParcel() {
    fillCart(5, 2);
    String id = read(place(key, "49.19"), "$.id");
    jobs.finishOrders();
    FakeFulfillmentService.pick(UUID.fromString(id));

    var own = send(HttpMethod.GET, "/orders/" + id + "/shipment", "");
    var managed = manage(HttpMethod.GET, "/managed-orders/" + id + "/shipment", "");
    var ofSomeoneElse = send(UUID.randomUUID(), HttpMethod.GET, "/orders/" + id + "/shipment", "");

    assertThat(own).hasStatusOk();
    assertThat(managed).hasStatusOk();
    assertThat(this.<String>read(own, "$.state")).isEqualTo("PICKING");
    assertThat(this.<String>read(managed, "$.state")).isEqualTo("PICKING");
    assertThat(ofSomeoneElse).hasStatus(HttpStatus.NOT_FOUND);
    assertThat(this.<String>read(manage(HttpMethod.GET, "/managed-orders/" + id, ""), "$.id"))
        .isEqualTo(id);
  }

  @Test
  void managersSeeStuckOrdersAndRetryThem() {
    fillCart(5, 2);
    String id = read(place(key, "49.19", "tok_lost_response"), "$.id");
    assertThat(stuck(id)).containsExactly("The payment provider did not answer.");
    double before = measuredStuck();
    update(id, "created_at = now() - interval '1 hour'");
    assertThat(measuredStuck()).isEqualTo(before + 1);
    assertThat(send(HttpMethod.GET, "/orders/" + id, "")).bodyText().doesNotContain("problem");

    var retried = manage(HttpMethod.POST, "/managed-orders/" + id + "/retry", "");

    assertThat(this.<String>read(retried, "$.state")).isEqualTo("CONFIRMED");
    assertThat(stuck(id)).isEmpty();
    assertThat(audit.find(null, id, Long.MAX_VALUE))
        .singleElement()
        .satisfies(entry -> assertThat(entry.details()).isEqualTo("State INVENTORY_RESERVED"));
  }

  @Test
  void aLatePaymentReservesTheStockAgain() {
    fillCart(5, 2);
    String id = read(place(key, "49.19", "tok_lost_response"), "$.id");
    FakeInventoryService.expireReservation(UUID.fromString(id));

    continueNow(id);

    assertThat(state(id)).isEqualTo("CONFIRMED");
    assertThat(reservedUnits()).isEqualTo(2);
    assertThat(FakeInventoryService.stateOf(reservationOf(id))).isEqualTo("CONFIRMED");
  }

  @Test
  void aLatePaymentIsReturnedWhenTheStockIsGone() {
    fillCart(5, 2);
    String id = read(place(key, "49.19", "tok_lost_response"), "$.id");
    FakeInventoryService.expireReservation(UUID.fromString(id));
    FakeInventoryService.sellOut(sku);

    continueNow(id);

    assertThat(state(id)).isEqualTo("CANCELLED");
    assertThat(FakePaymentService.moneyOf(id)).contains("VOIDED").doesNotContain("HELD");
  }

  @Test
  void cancellingAnUnknownPaymentFindsOutAndReturnsTheMoney() {
    fillCart(5, 2);
    String id = read(place(key, "49.19", "tok_lost_response"), "$.id");
    assertThat(FakePaymentService.moneyOf(id)).contains("HELD");

    assertThat(this.<String>read(cancel(id), "$.state")).isEqualTo("CANCELLED");

    assertThat(FakePaymentService.moneyOf(id)).contains("VOIDED").doesNotContain("HELD");
  }

  @Test
  void aLostAnswerToACancellationIsFinishedLater() {
    fillCart(5, 2);
    String id = read(place(key, "49.19", "tok_void_lost"), "$.id");

    assertThat(this.<String>read(cancel(id), "$.state")).isEqualTo("CANCELLING");
    assertThat(reservedUnits()).as("others can already buy it").isZero();

    continueNow(id);
    assertThat(state(id)).isEqualTo("CANCELLED");
  }

  @Test
  void cancellingJustBeforeThePaymentStartsPreventsIt() {
    fillCart(5, 2);
    var slowPayments = mock(Payments.class, AdditionalAnswers.delegatesTo(payments));
    doAnswer(
            call -> {
              UUID id = call.getArgument(0);
              assertThat(this.<String>read(cancel(id.toString()), "$.state"))
                  .isEqualTo("CANCELLED");
              return payments.authorize(id, call.getArgument(1), call.getArgument(2));
            })
        .when(slowPayments)
        .authorize(any(), any(), any());

    var order = process(stock, slowPayments).place(placeOrder());

    assertThat(order.state()).isEqualTo(OrderState.CANCELLED);
    assertThat(FakePaymentService.moneyOf(order.id().toString())).isEqualTo("[]");
    assertThat(reservedUnits()).isZero();
  }

  /** Both have found the order at the same moment. */
  @Test
  void twoServersDoNotRepeatEachOthersWork() {
    fillCart(5, 2);
    UUID id = UUID.fromString(read(place(key, "49.19", "tok_unavailable"), "$.id"));
    update(id.toString(), "next_attempt_at = now() - interval '1 minute'");
    var provider = mock(Payments.class);
    when(provider.authorize(any(), any(), any())).thenReturn(PaymentStatus.UNKNOWN);

    process(stock, provider).resumeIfDue(id);
    process(stock, provider).resumeIfDue(id);

    verify(provider, times(1)).authorize(any(), any(), any());
  }

  @ParameterizedTest
  @ValueSource(strings = {"CREATED", "INVENTORY_RESERVED", "PAYMENT_AUTHORIZED"})
  void continuesAfterACrashThatHappenedBeforeTheNextStepWasSaved(String lastSaved) {
    fillCart(5, 2);
    String id = read(place(key, "49.19"), "$.id");
    update(
        id,
        "state = '%s', payment_token = %s, next_attempt_at = now() + interval '1 minute'"
            .formatted(lastSaved, "PAYMENT_AUTHORIZED".equals(lastSaved) ? "NULL" : "'tok_x'"));
    jobs.finishOrders();
    assertThat(state(id)).as("too young to be stuck").isEqualTo(lastSaved);

    continueNow(id);

    assertThat(state(id)).isEqualTo("CONFIRMED");
    assertThat(reservedUnits()).isEqualTo(2);
    assertThat(FakePaymentService.moneyOf(id)).containsOnlyOnce("HELD");
  }

  @Test
  void aFailedCancellationIsFinishedLater() {
    fillCart(5, 2);
    String id = read(place(key, "49.19"), "$.id");
    UUID reservation = reservationOf(id);
    // Makes the call to inventory fail.
    update(id, "reservation_id = gen_random_uuid()");

    var cancelled = cancel(id);
    assertThat(cancelled).hasStatusOk();
    assertThat(this.<String>read(cancelled, "$.state")).isEqualTo("CANCELLING");
    assertThat(stuck(id)).containsExactly("NotFound");

    update(id, "reservation_id = '" + reservation + "'::uuid");
    continueNow(id);
    assertThat(state(id)).isEqualTo("CANCELLED");
    assertThat(reservedUnits()).isZero();
  }

  @Test
  void cancellingWhileStockIsBeingReservedLeavesNothingReserved() {
    fillCart(5, 2);
    var slowStock = mock(StockReservations.class, AdditionalAnswers.delegatesTo(stock));
    doAnswer(
            call -> {
              UUID id = call.getArgument(0);
              cancel(id.toString());
              return stock.reserve(id, call.getArgument(1));
            })
        .when(slowStock)
        .reserve(any(), any());

    var order = process(slowStock, payments).place(placeOrder());

    assertThat(order.state()).isEqualTo(OrderState.CANCELLED);
    assertThat(reservedUnits()).isZero();
  }

  @Test
  void anOrderWaitsWhileTheInventoryIsDownAndIsNeverRejected() {
    fillCart(5, 2);
    FakeInventoryService.setBroken(sku, true);

    var placed = place(key, "49.19");
    String id = read(placed, "$.id");

    assertThat(placed).hasStatus(HttpStatus.CREATED);
    assertThat(state(id)).isEqualTo("CREATED");
    assertThat(stuck(id)).containsExactly("UnavailableException");
    assertThat(FakePaymentService.moneyOf(id)).isEqualTo("[]");

    FakeInventoryService.setBroken(sku, false);
    continueNow(id);
    assertThat(state(id)).isEqualTo("CONFIRMED");
    assertThat(reservedUnits()).isEqualTo(2);
  }

  @Test
  void lostAnswersFromTheInventoryNeverHoldStockTwice() {
    fillCart(5, 2);
    FakeInventoryService.loseAnswers(sku);

    String id = read(place(key, "49.19"), "$.id");
    assertThat(state(id)).isEqualTo("CREATED");
    assertThat(reservedUnits()).as("held, but we do not know it").isEqualTo(2);
    continueNow(id);
    assertThat(state(id)).as("the confirmation got lost").isEqualTo("PAYMENT_AUTHORIZED");
    continueNow(id);
    assertThat(state(id)).isEqualTo("CONFIRMED");
    assertThat(reservedUnits()).isEqualTo(2);

    assertThat(this.<String>read(cancel(id), "$.state")).isEqualTo("CANCELLING");
    continueNow(id);
    assertThat(state(id)).isEqualTo("CANCELLED");
    assertThat(reservedUnits()).isZero();
    assertThat(FakePaymentService.moneyOf(id)).doesNotContain("HELD");
  }

  @Test
  void aCartThatWasChangedAfterOrderingIsKept() {
    fillCart(5, 2);
    UUID ordered = carts.get(customer).revision();
    setQuantity(3);

    carts.clearIfUnchanged(customer, ordered);
    assertThat(cartSize()).isEqualTo(1);

    carts.clearIfUnchanged(customer, carts.get(customer).revision());
    assertThat(cartSize()).isZero();
  }

  private void fillCart(int unitsInStock, int quantity) {
    FakeCatalogService.sell(sku, "Shirt", "20.00");
    FakeInventoryService.addStock(sku, unitsInStock);
    setQuantity(quantity);
  }

  private void setQuantity(int quantity) {
    assertThat(send(HttpMethod.PUT, "/cart/items/" + sku, "{\"quantity\": %d}".formatted(quantity)))
        .hasStatusOk();
  }

  private UUID reservationOf(String orderId) {
    return jdbc.sql("SELECT reservation_id FROM orders.customer_order WHERE id = ?::uuid")
        .param(orderId)
        .query(UUID.class)
        .single();
  }

  /** Creates a process with some parts replaced, to control what happens in between. */
  private OrderProcess process(StockReservations stock, Payments payments) {
    return new OrderProcess(
        orders,
        queries,
        carts,
        stock,
        payments,
        shipments,
        events,
        audit,
        transaction,
        settings,
        ObservationRegistry.NOOP);
  }

  private PlaceOrder placeOrder() {
    return new PlaceOrder(
        customer,
        key,
        new Address("Ana Diaz", "1 Main St", null, "Austin", "TX", "78701", "US"),
        "tok_approved",
        Money.usd(new BigDecimal("49.19")));
  }

  /** Returns the types of all events with this key, oldest first. */
  private List<String> events(String orderId) {
    return jdbc.sql("SELECT type FROM platform.outbox_event WHERE key = ? ORDER BY position")
        .param(orderId)
        .query(String.class)
        .list();
  }

  private String payload(String orderId, String type) {
    return jdbc.sql("SELECT payload FROM platform.outbox_event WHERE key = ? AND type = ?")
        .param(orderId)
        .param(type)
        .query(String.class)
        .single();
  }

  /** Returns the problem of the order, if it is in the list of stuck orders. */
  private List<String> stuck(String id) {
    var all = manage(HttpMethod.GET, "/managed-orders/stuck?size=100", "");
    return read(all, "$.items[?(@.id == '%s')].problem".formatted(id));
  }

  private void placedHoursAgo(String id, int hours) {
    jdbc.sql(
            """
            UPDATE orders.order_state_change SET changed_at = now() - :hours * interval '1 hour'
            WHERE order_id = :id::uuid AND position = 0
            """)
        .param("hours", hours)
        .param("id", id)
        .update();
  }

  /** What operators see. Orders of other tests can be included. */
  private double measuredStuck() {
    return measurements.measurements().getFirst().source().get().doubleValue();
  }

  /** Runs the job as if the waiting time of the order was over. */
  private void continueNow(String id) {
    update(id, "next_attempt_at = now() - interval '1 minute'");
    jobs.finishOrders();
  }

  private MvcTestResult place(UUID idempotencyKey, String expectedTotal) {
    return place(idempotencyKey, expectedTotal, "tok_approved");
  }

  private MvcTestResult place(UUID idempotencyKey, String expectedTotal, String token) {
    return mvc.post()
        .uri("/api/v1/orders")
        .with(user(customer.toString()).authorities(new SimpleGrantedAuthority("orders:place")))
        .header("Idempotency-Key", idempotencyKey)
        .contentType(MediaType.APPLICATION_JSON)
        .content(body(expectedTotal).replace("tok_approved", token))
        .exchange();
  }

  private static String body(String expectedTotal) {
    return """
    {"shippingAddress": {"recipient": "Ana Diaz", "line1": "1 Main St", "city": "Austin",
     "region": "TX", "postalCode": "78701", "country": "US"},
     "paymentToken": "tok_approved", "expectedTotal": %s}
    """
        .formatted(expectedTotal);
  }

  private MvcTestResult cancel(String id) {
    return send(HttpMethod.POST, "/orders/" + id + "/cancel", "");
  }

  private MvcTestResult send(HttpMethod method, String path, String body) {
    return send(customer, method, path, body);
  }

  private MvcTestResult send(UUID customer, HttpMethod method, String path, String body) {
    return exchange(customer.toString(), List.of("orders:place"), method, path, body);
  }

  private MvcTestResult manage(HttpMethod method, String path, String body) {
    var permissions = List.of("stock:manage", "orders:manage");
    return exchange("manager", permissions, method, path, body);
  }

  private MvcTestResult exchange(
      String user, List<String> permissions, HttpMethod method, String path, String body) {
    return mvc.method(method)
        .uri("/api/v1" + path)
        .with(
            user(user).authorities(permissions.stream().map(SimpleGrantedAuthority::new).toList()))
        .header("Idempotency-Key", UUID.randomUUID())
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  /** Starts ten requests at the same moment, each in its own thread. */
  private static List<MvcTestResult> tenAtTheSameTime(Supplier<MvcTestResult> request)
      throws Exception {
    var ready = new CyclicBarrier(10);
    var tasks = new ArrayList<Callable<MvcTestResult>>();
    for (int i = 0; i < 10; i++) {
      tasks.add(() -> {
        ready.await();
        return request.get();
      });
    }
    try (var executor = Executors.newFixedThreadPool(10)) {
      var results = new ArrayList<MvcTestResult>();
      for (var future : executor.invokeAll(tasks)) {
        results.add(future.get());
      }
      return results;
    }
  }

  private void update(String id, String changes) {
    jdbc.sql("UPDATE orders.customer_order SET " + changes + " WHERE id = ?::uuid")
        .param(id)
        .update();
  }

  private String state(String id) {
    return read(send(HttpMethod.GET, "/orders/" + id, ""), "$.state");
  }

  private List<String> states(MvcTestResult order) {
    return read(order, "$.history[*].state");
  }

  private int cartSize() {
    return this.<Integer>read(send(HttpMethod.GET, "/cart", ""), "$.items.length()");
  }

  private int orderCount() {
    return this.<Integer>read(send(HttpMethod.GET, "/orders", ""), "$.totalItems");
  }

  private int reservedUnits() {
    return FakeInventoryService.reservedUnits(sku);
  }

  private static String unique() {
    return UUID.randomUUID().toString().substring(0, 13).toUpperCase();
  }

  private <T> T read(MvcTestResult result, String path) {
    try {
      return JsonPath.read(result.getResponse().getContentAsString(), path);
    } catch (UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }
}
