package com.atlascommerce.cart;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.TestcontainersConfiguration;
import com.atlascommerce.cart.internal.application.CartService;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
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
    setQuantity(createProduct("10.00").sku(), 2);
    var cart = setQuantity(createProduct("5.50").sku(), 1);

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
    String sku = createProduct("60.00").sku();
    setQuantity(sku, 2);
    setQuantity(sku, 2);

    assertThat(this.<Integer>read(cart(), "$.items[0].quantity")).isEqualTo(2);
    assertThat(send(HttpMethod.DELETE, "/cart/items/" + sku, "")).hasStatusOk();
    assertThat(send(HttpMethod.DELETE, "/cart/items/" + sku, "")).hasStatusOk();
    assertThat(this.<Integer>read(cart(), "$.items.length()")).isZero();
  }

  @Test
  void customersNeverSeeAnotherCart() {
    setQuantity(createProduct("10.00").sku(), 1);

    var other =
        mvc.get().uri("/api/v1/cart").with(customer(UUID.randomUUID().toString())).exchange();

    assertThat(this.<Integer>read(other, "$.items.length()")).isZero();
  }

  @Test
  void alwaysUsesTheCurrentPrice() {
    var product = createProduct("60.00");
    // Puts the old price in the product cache.
    mvc.get().uri("/api/v1/products/" + product.id()).exchange();
    setQuantity(product.sku(), 1);

    jdbc.sql("UPDATE catalog.product SET price_amount = 70 WHERE id = ?::uuid")
        .param(product.id())
        .update();

    assertThat(this.<Double>read(cart(), "$.items[0].unitPrice.amount")).isEqualTo(70.0);
  }

  @Test
  void aProductWeNoLongerSellBlocksTheOrderButIsNotCharged() {
    var gone = createProduct("60.00");
    setQuantity(gone.sku(), 1);
    setQuantity(createProduct("70.00").sku(), 1);

    manage("/products/" + gone.id() + "/deactivate", "");

    var cart = cart();
    assertThat(this.<Boolean>read(cart, "$.items[0].available")).isFalse();
    assertThat(this.<Double>read(cart, "$.totals.subtotal.amount")).isEqualTo(70.0);
    assertThat(this.<Boolean>read(cart, "$.canBeOrdered")).isFalse();
    assertThat(setQuantity(gone.sku(), 2)).hasStatus(HttpStatus.NOT_FOUND);

    send(HttpMethod.DELETE, "/cart/items/" + gone.sku(), "");
    assertThat(this.<Boolean>read(cart(), "$.canBeOrdered")).isTrue();
  }

  @Test
  void rejectsInvalidQuantitiesAndUnknownProducts() {
    String sku = createProduct("10.00").sku();

    assertThat(setQuantity(sku, 0)).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(setQuantity(sku, 100)).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(setQuantity("UNKNOWN-SKU", 1)).hasStatus(HttpStatus.NOT_FOUND);
  }

  @Test
  void appliesAPromotionOnlyWhileItIsValid() {
    String code = "SAVE-" + unique();
    String id = read(createPromotion(code, "PERCENT", "10", "100"), "$.id");
    String sku = createProduct("60.00").sku();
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
    String sku = createProduct("10.00").sku();
    setQuantity(sku, 1);
    makeOld();

    assertThat(this.<Integer>read(cart(), "$.items.length()")).isZero();

    // Using it again must not bring the old items back.
    setQuantity(createProduct("20.00").sku(), 1);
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
      skus.add(createProduct("1.00").sku());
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

  private record TestProduct(String id, String sku) {}

  private TestProduct createProduct(String price) {
    String category =
        read(manage("/categories", "{\"name\": \"C-%s\"}".formatted(unique())), "$.id");
    String sku = "SKU-" + unique();
    String body =
        """
        {"sku": "%s", "name": "Product", "description": "", "price": %s, "categoryId": "%s"}
        """
            .formatted(sku, price, category);
    return new TestProduct(read(manage("/products", body), "$.id"), sku);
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
