package com.atlascommerce.cart;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.FakeCatalogService;
import com.atlascommerce.TestcontainersConfiguration;
import com.atlascommerce.cart.internal.application.CartService;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class CartApiTests {

  @Autowired private MockMvcTester mvc;
  @Autowired private JdbcClient jdbc;
  @Autowired private CartService carts;

  private final String customer = UUID.randomUUID().toString();

  @Test
  void aNewCustomerHasAnEmptyCart() {
    var cart = cart();

    assertThat(cart).hasStatusOk();
    assertThat(total(cart)).isEqualTo(0.0);
    assertThat(this.<Boolean>read(cart, "$.canBeOrdered")).isFalse();
  }

  @Test
  void calculatesTheCart() {
    setQuantity(createProduct("10.00"), 2);
    var cart = setQuantity(createProduct("5.50"), 1);

    assertThat(cart).hasStatusOk();
    assertThat(this.<Integer>read(cart, "$.items.length()")).isEqualTo(2);
    assertThat(this.<Double>read(cart, "$.items[0].lineTotal.amount")).isEqualTo(20.0);
    assertThat(this.<Double>read(cart, "$.totals.subtotal.amount")).isEqualTo(25.5);
    assertThat(this.<Double>read(cart, "$.totals.tax.amount")).isEqualTo(2.04);
    assertThat(this.<Double>read(cart, "$.totals.shipping.amount")).isEqualTo(5.99);
    assertThat(total(cart)).isEqualTo(33.53);
    assertThat(this.<Boolean>read(cart, "$.canBeOrdered")).isTrue();
  }

  @Test
  void repeatingARequestDoesNotAddMore() {
    String sku = createProduct("60.00");
    setQuantity(sku, 2);
    setQuantity(sku, 2);

    assertThat(this.<Integer>read(cart(), "$.items[0].quantity")).isEqualTo(2);
    assertThat(send(HttpMethod.DELETE, "/cart/items/" + sku, "")).hasStatusOk();
    assertThat(send(HttpMethod.DELETE, "/cart/items/" + sku, "")).hasStatusOk();
    assertThat(this.<Integer>read(cart(), "$.items.length()")).isZero();
  }

  @Test
  void customersNeverSeeAnotherCart() {
    setQuantity(createProduct("10.00"), 1);

    var other =
        mvc.get().uri("/api/v1/cart").with(customer(UUID.randomUUID().toString())).exchange();

    assertThat(this.<Integer>read(other, "$.items.length()")).isZero();
  }

  @Test
  void alwaysUsesTheCurrentPrice() {
    var product = createProduct("60.00");
    setQuantity(product, 1);

    FakeCatalogService.sell(product, "Product", "70.00");

    assertThat(this.<Double>read(cart(), "$.items[0].unitPrice.amount")).isEqualTo(70.0);
  }

  @Test
  void aProductWeNoLongerSellBlocksTheOrderButIsNotCharged() {
    var gone = createProduct("60.00");
    setQuantity(gone, 1);
    setQuantity(createProduct("70.00"), 1);

    FakeCatalogService.stopSelling(gone);

    var cart = cart();
    assertThat(this.<Boolean>read(cart, "$.items[0].available")).isFalse();
    assertThat(this.<Double>read(cart, "$.totals.subtotal.amount")).isEqualTo(70.0);
    assertThat(this.<Boolean>read(cart, "$.canBeOrdered")).isFalse();
    assertThat(setQuantity(gone, 2)).hasStatus(HttpStatus.NOT_FOUND);

    send(HttpMethod.DELETE, "/cart/items/" + gone, "");
    assertThat(this.<Boolean>read(cart(), "$.canBeOrdered")).isTrue();
  }

  @Test
  void rejectsInvalidQuantitiesAndUnknownProducts() {
    String sku = createProduct("10.00");

    assertThat(setQuantity(sku, 0)).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(setQuantity(sku, 100)).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(setQuantity("UNKNOWN-SKU", 1)).hasStatus(HttpStatus.NOT_FOUND);
  }

  @ParameterizedTest
  @ValueSource(strings = {"lowercase", "A,B,C", "A&sku=B", "X", "%7Bx%7D"})
  void onlySkusReachTheCatalog(String sku) {
    assertThat(setQuantity(sku, 1)).hasStatus(HttpStatus.BAD_REQUEST);
  }

  @Test
  void withoutTheCatalogThereAreNoPricesButNothingIsLost() {
    String shirt = createProduct("10.00");
    String lamp = createProduct("20.00");
    setQuantity(shirt, 1);
    setQuantity(lamp, 1);
    FakeCatalogService.setBroken(lamp, true);

    assertThat(cart()).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(setQuantity(lamp, 5)).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);
    // The change is saved, but the answer needs prices.
    assertThat(setQuantity(shirt, 3)).hasStatus(HttpStatus.SERVICE_UNAVAILABLE);

    FakeCatalogService.setBroken(lamp, false);
    assertThat(this.<Double>read(cart(), "$.totals.subtotal.amount")).isEqualTo(50.0);
  }

  @Test
  void appliesAPromotionOnlyWhileItIsValid() {
    String code = "SAVE-" + unique();
    String id = read(createPromotion(code, "PERCENT", "10", "100"), "$.id");
    String sku = createProduct("60.00");
    setQuantity(sku, 1);

    var tooSmall = applyPromotion(code.toLowerCase());
    assertThat(tooSmall).hasStatusOk();
    assertThat(this.<Double>read(tooSmall, "$.totals.discount.amount")).isEqualTo(0.0);
    assertThat(this.<String>read(tooSmall, "$.promotionProblem")).contains("100.00");

    var enough = setQuantity(sku, 2);
    assertThat(this.<Double>read(enough, "$.totals.discount.amount")).isEqualTo(12.0);
    assertThat(this.<String>read(enough, "$.promotionProblem")).isNull();
    assertThat(total(enough)).isEqualTo(116.64);

    manage("/promotions/" + id + "/deactivate", "");
    var ended = cart();
    assertThat(this.<Double>read(ended, "$.totals.discount.amount")).isEqualTo(0.0);
    assertThat(this.<String>read(ended, "$.promotionProblem")).isNotBlank();
    assertThat(applyPromotion(code)).hasStatus(HttpStatus.NOT_FOUND);

    var removed = send(HttpMethod.DELETE, "/cart/promotion", "");
    assertThat(this.<String>read(removed, "$.promotionCode")).isNull();
  }

  @Test
  void anEmptiedCartKeepsItsPromotion() {
    String code = "KEEP-" + unique();
    createPromotion(code, "PERCENT", "10", "0");
    String sku = createProduct("60.00");
    setQuantity(sku, 1);
    applyPromotion(code);

    send(HttpMethod.DELETE, "/cart/items/" + sku, "");

    assertThat(this.<Integer>read(cart(), "$.items.length()")).isZero();
    assertThat(this.<String>read(cart(), "$.promotionCode")).isEqualTo(code);
  }

  @Test
  void rejectsWrongPromotions() {
    String code = "CODE-" + unique();

    assertThat(createPromotion(code, "PERCENT", "101", "0")).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(createPromotion("no spaces", "PERCENT", "10", "0"))
        .hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(createPromotion(code, "AMOUNT", "101", "0")).hasStatus(HttpStatus.CREATED);
    assertThat(createPromotion(code, "AMOUNT", "5", "0")).hasStatus(HttpStatus.CONFLICT);
  }

  @Test
  void anOldCartIsEmptyAndGetsDeleted() {
    String sku = createProduct("10.00");
    setQuantity(sku, 1);
    makeOld();

    assertThat(this.<Integer>read(cart(), "$.items.length()")).isZero();

    // Using it again must not bring the old items back.
    setQuantity(createProduct("20.00"), 1);
    assertThat(this.<Integer>read(cart(), "$.items.length()")).isEqualTo(1);

    makeOld();
    carts.deleteExpired();
    assertThat(
            jdbc.sql("SELECT count(*) FROM cart.cart WHERE customer_id = ?::uuid")
                .param(customer)
                .query(Integer.class)
                .single())
        .isZero();
  }

  @Test
  void tabsCannotExceedTheLimitTogether() throws Exception {
    var skus = new ArrayList<String>();
    for (int i = 0; i < 55; i++) {
      skus.add(createProduct("1.00"));
    }
    for (String sku : skus.subList(0, 45)) {
      setQuantity(sku, 1);
    }

    var ready = new CyclicBarrier(10);
    var tabs =
        skus.subList(45, 55).stream()
            .map(sku ->
                (Callable<Integer>)
                    () -> {
                      ready.await();
                      return setQuantity(sku, 1).getResponse().getStatus();
                    })
            .toList();
    try (var executor = Executors.newFixedThreadPool(10)) {
      int added = 0;
      for (var result : executor.invokeAll(tabs)) {
        added += result.get() == 200 ? 1 : 0;
      }
      assertThat(added).isEqualTo(5);
    }
    assertThat(this.<Integer>read(cart(), "$.items.length()")).isEqualTo(50);
  }

  private static String createProduct(String price) {
    String sku = "SKU-" + unique();
    FakeCatalogService.sell(sku, "Product", price);
    return sku;
  }

  private MvcTestResult createPromotion(String code, String type, String value, String minimum) {
    return manage(
        "/promotions",
        """
        {"code": "%s", "type": "%s", "value": %s, "minimumSubtotal": %s,
         "startsAt": "2020-01-01T00:00:00Z", "endsAt": "2100-01-01T00:00:00Z"}
        """
            .formatted(code, type, value, minimum));
  }

  private void makeOld() {
    jdbc.sql(
            """
            UPDATE cart.cart SET updated_at = now() - interval '30 days'
            WHERE customer_id = ?::uuid
            """)
        .param(customer)
        .update();
  }

  private MvcTestResult cart() {
    return send(HttpMethod.GET, "/cart", "");
  }

  private MvcTestResult setQuantity(String sku, int quantity) {
    return send(HttpMethod.PUT, "/cart/items/" + sku, "{\"quantity\": %d}".formatted(quantity));
  }

  private MvcTestResult applyPromotion(String code) {
    return send(HttpMethod.PUT, "/cart/promotion", "{\"code\": \"%s\"}".formatted(code));
  }

  private MvcTestResult send(HttpMethod method, String path, String body) {
    return mvc.method(method)
        .uri("/api/v1" + path)
        .with(customer(customer))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private MvcTestResult manage(String path, String body) {
    return mvc.post()
        .uri("/api/v1" + path)
        .with(user("manager").authorities(new SimpleGrantedAuthority("catalog:manage")))
        .contentType(MediaType.APPLICATION_JSON)
        .content(body)
        .exchange();
  }

  private static org.springframework.test.web.servlet.request.RequestPostProcessor customer(
      String id) {
    return user(id).authorities(new SimpleGrantedAuthority("orders:place"));
  }

  private static String unique() {
    return UUID.randomUUID().toString().substring(0, 13).toUpperCase();
  }

  private double total(MvcTestResult cart) {
    return this.<Double>read(cart, "$.totals.total.amount");
  }

  private <T> T read(MvcTestResult result, String path) {
    try {
      return JsonPath.read(result.getResponse().getContentAsString(), path);
    } catch (java.io.UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }
}
