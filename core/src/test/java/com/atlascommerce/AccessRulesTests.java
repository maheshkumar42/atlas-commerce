package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Checks who may call each endpoint. Add a line here for every new endpoint. */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AccessRulesTests {

  /** Those of people, and one of a service. The identity service gives them to the roles. */
  private static final List<String> PERMISSIONS =
      List.of(
          "orders:place",
          "orders:manage",
          "catalog:manage",
          "stock:read",
          "stock:manage",
          "shipments:manage",
          "payments:manage",
          "reports:read",
          "users:manage",
          "audit:read",
          "events:manage",
          "customers:read");

  @Autowired private MockMvcTester mvc;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping endpoints;

  @Test
  void everyEndpointDeclaresWhoMayCallIt() {
    assertThat(endpoints.getHandlerMethods().values())
        .filteredOn(method -> method.getBeanType().getName().startsWith("com.atlascommerce"))
        .hasSizeGreaterThan(25)
        .allMatch(AccessRulesTests::declaresAccess);
  }

  private static boolean declaresAccess(HandlerMethod method) {
    return method.hasMethodAnnotation(PreAuthorize.class)
        || AnnotatedElementUtils.hasAnnotation(method.getBeanType(), PreAuthorize.class);
  }

  @ParameterizedTest
  @CsvSource({
    "GET,  /audit-entries,                audit:read",
    "GET,  /events/status,                events:manage",
    "GET,  /events/dead-letters,          events:manage",
    "POST, /events/dead-letters/{id}/retry, events:manage",
    "DELETE, /events/dead-letters/{id},   events:manage",
    "POST, /events/read-models/{id}/rebuild, events:manage",
    "GET,  /reports/sales,                reports:read",
    "GET,  /reports/best-sellers,         reports:read",
    "GET,  /reports/payments,             reports:read",
    "GET,  /reports/shipping,             reports:read",
    "GET,  /reports/stock,                stock:read",
    "GET,  /reports/warehouses,           stock:read",
    "GET,  /reports/low-stock,            stock:read",
    "GET,  /cart,                         orders:place",
    "PUT,  /cart/items/SKU-1,             orders:place",
    "DELETE, /cart/items/SKU-1,           orders:place",
    "DELETE, /cart,                       orders:place",
    "PUT,  /cart/promotion,               orders:place",
    "DELETE, /cart/promotion,             orders:place",
    "GET,  /promotions,                   catalog:manage",
    "POST, /promotions,                   catalog:manage",
    "POST, /promotions/{id}/deactivate,   catalog:manage",
    "POST, /orders,                       orders:place",
    "GET,  /orders,                       orders:place",
    "GET,  /orders/{id},                  orders:place",
    "POST, /orders/{id}/cancel,           orders:place",
    "GET,  /managed-orders,               orders:manage",
    "GET,  /managed-orders/{id},          orders:manage",
    "POST, /managed-orders/{id}/cancel,   orders:manage",
    "GET,  /managed-orders/stuck,         orders:manage",
    "POST, /managed-orders/{id}/retry,    orders:manage",
    "GET,  /orders/{id}/shipment,         orders:place",
    "GET,  /managed-orders/{id}/shipment, orders:manage",
  })
  void protectedEndpointsNeedTheRightPermission(String method, String path, String needed) {
    assertThat(status(method, path, null)).as("no token").isEqualTo(401);
    for (String permission : PERMISSIONS) {
      int status = status(method, path, permission);
      if (permission.equals(needed)) {
        assertThat(status).as(permission).isNotIn(400, 401, 403, 500);
      } else {
        assertThat(status).as(permission).isEqualTo(403);
      }
    }
  }

  private int status(String method, String path, String permission) {
    String id = UUID.randomUUID().toString();
    // Has every field of every request, because Spring validates the body before the permission.
    String body =
        """
        {"name": "%1$s", "code": "%2$s", "sku": "SKU-1", "description": "", "price": 1,
         "categoryId": "%1$s", "warehouseId": "%1$s", "quantity": 1, "reason": "Test",
         "email": "%1$s@example.com", "roles": ["CUSTOMER"], "version": 0,
         "type": "PERCENT", "value": 10, "minimumSubtotal": 0,
         "startsAt": "2026-01-01T00:00:00Z", "endsAt": "2027-01-01T00:00:00Z", "expectedTotal": 1,
         "paymentToken": "tok_approved", "amount": 1,
         "carrier": "Test", "trackingNumber": "TEST-1", "note": "Test",
         "shippingAddress": {"recipient": "Test", "line1": "Test", "city": "Test",
          "postalCode": "1", "country": "US"}}
        """
            .formatted(id, id.substring(0, 18).toUpperCase());
    var request =
        mvc.method(HttpMethod.valueOf(method))
            .uri("/api/v1" + path.replace("{id}", id))
            .header("Idempotency-Key", id)
            .param("warehouseId", id)
            .contentType(MediaType.APPLICATION_JSON)
            .content(body);
    if (permission != null) {
      request = request.with(user(id).authorities(new SimpleGrantedAuthority(permission)));
    }
    return request.exchange().getResponse().getStatus();
  }
}
