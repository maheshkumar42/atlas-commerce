package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.identity.internal.domain.Role;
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
    "GET,  /products",
    "GET,  /products/{id}",
    "GET,  /categories",
    "GET,  /categories/{id}",
    "POST, /auth/register",
    "POST, /auth/refresh",
    "POST, /auth/logout",
    "POST, /auth/password-reset",
    "POST, /auth/password-reset/confirm",
  })
  void publicEndpointsNeedNoToken(String method, String path) {
    assertThat(status(method, path, null)).isNotIn(401, 403, 500);
  }

  @ParameterizedTest
  @CsvSource({
    "GET,  /products/{id}/price-history,  INVENTORY_MANAGER",
    "POST, /products,                     INVENTORY_MANAGER",
    "PUT,  /products/{id},                INVENTORY_MANAGER",
    "PUT,  /products/{id}/price,          INVENTORY_MANAGER",
    "POST, /products/{id}/activate,       INVENTORY_MANAGER",
    "POST, /products/{id}/deactivate,     INVENTORY_MANAGER",
    "POST, /categories,                   INVENTORY_MANAGER",
    "PUT,  /categories/{id},              INVENTORY_MANAGER",
    "GET,  /warehouses,                   INVENTORY_MANAGER ORDER_MANAGER WAREHOUSE_MANAGER",
    "GET,  /warehouses/{id},              INVENTORY_MANAGER ORDER_MANAGER WAREHOUSE_MANAGER",
    "POST, /warehouses,                   INVENTORY_MANAGER",
    "PUT,  /warehouses/{id},              INVENTORY_MANAGER",
    "POST, /warehouses/{id}/activate,     INVENTORY_MANAGER",
    "POST, /warehouses/{id}/deactivate,   INVENTORY_MANAGER",
    "GET,  /stock/SKU-1,                  INVENTORY_MANAGER ORDER_MANAGER WAREHOUSE_MANAGER",
    "GET,  /stock/SKU-1/movements,        INVENTORY_MANAGER ORDER_MANAGER WAREHOUSE_MANAGER",
    "GET,  /stock/discrepancies,          INVENTORY_MANAGER",
    "POST, /stock/SKU-1/rebuild,          INVENTORY_MANAGER",
    "POST, /stock/receipts,               INVENTORY_MANAGER",
    "POST, /stock/adjustments,            INVENTORY_MANAGER",
    "GET,  /users/{id},                   SYSTEM_ADMIN",
    "POST, /users/search,                 SYSTEM_ADMIN",
    "PUT,  /users/{id}/roles,             SYSTEM_ADMIN",
    "POST, /users/{id}/activate,          SYSTEM_ADMIN",
    "POST, /users/{id}/deactivate,        SYSTEM_ADMIN",
    "GET,  /audit-entries,                SYSTEM_ADMIN",
    "GET,  /events/status,                SYSTEM_ADMIN",
    "GET,  /events/dead-letters,          SYSTEM_ADMIN",
    "POST, /events/dead-letters/{id}/retry, SYSTEM_ADMIN",
    "DELETE, /events/dead-letters/{id},   SYSTEM_ADMIN",
    "POST, /events/read-models/{id}/rebuild, SYSTEM_ADMIN",
    "GET,  /reports/sales,                ORDER_MANAGER PAYMENT_ADMIN",
    "GET,  /reports/best-sellers,         ORDER_MANAGER PAYMENT_ADMIN",
    "GET,  /reports/payments,             ORDER_MANAGER PAYMENT_ADMIN",
    "GET,  /reports/shipping,             ORDER_MANAGER PAYMENT_ADMIN",
    "GET,  /reports/stock,                INVENTORY_MANAGER ORDER_MANAGER WAREHOUSE_MANAGER",
    "GET,  /reports/warehouses,           INVENTORY_MANAGER ORDER_MANAGER WAREHOUSE_MANAGER",
    "GET,  /reports/low-stock,            INVENTORY_MANAGER ORDER_MANAGER WAREHOUSE_MANAGER",
    "GET,  /notifications,                ORDER_MANAGER",
    "POST, /notifications/{id}/send-again, ORDER_MANAGER",
    "GET,  /cart,                         CUSTOMER",
    "PUT,  /cart/items/SKU-1,             CUSTOMER",
    "DELETE, /cart/items/SKU-1,           CUSTOMER",
    "DELETE, /cart,                       CUSTOMER",
    "PUT,  /cart/promotion,               CUSTOMER",
    "DELETE, /cart/promotion,             CUSTOMER",
    "GET,  /promotions,                   INVENTORY_MANAGER",
    "POST, /promotions,                   INVENTORY_MANAGER",
    "POST, /promotions/{id}/deactivate,   INVENTORY_MANAGER",
    "POST, /orders,                       CUSTOMER",
    "GET,  /orders,                       CUSTOMER",
    "GET,  /orders/{id},                  CUSTOMER",
    "POST, /orders/{id}/cancel,           CUSTOMER",
    "GET,  /managed-orders,               ORDER_MANAGER",
    "GET,  /managed-orders/{id},          ORDER_MANAGER",
    "POST, /managed-orders/{id}/cancel,   ORDER_MANAGER",
    "GET,  /managed-orders/stuck,         ORDER_MANAGER",
    "POST, /managed-orders/{id}/retry,    ORDER_MANAGER",
    "GET,  /orders/{id}/shipment,         CUSTOMER",
    "GET,  /managed-orders/{id}/shipment, ORDER_MANAGER",
    "GET,  /shipments,                    WAREHOUSE_MANAGER",
    "GET,  /shipments/{id},               WAREHOUSE_MANAGER",
    "POST, /shipments/{id}/pick,          WAREHOUSE_MANAGER",
    "POST, /shipments/{id}/pack,          WAREHOUSE_MANAGER",
    "POST, /shipments/{id}/ship,          WAREHOUSE_MANAGER",
    "POST, /shipments/{id}/notes,         WAREHOUSE_MANAGER",
    "POST, /shipments/{id}/deliver,       WAREHOUSE_MANAGER",
    "POST, /shipments/{id}/fail,          WAREHOUSE_MANAGER",
    "GET,  /payments,                     PAYMENT_ADMIN",
    "GET,  /payments/{id},                PAYMENT_ADMIN",
    "POST, /payments/{id}/refunds,        PAYMENT_ADMIN",
    "GET,  /payment-reconciliations,      PAYMENT_ADMIN",
    "GET,  /payment-reconciliations/{id}, PAYMENT_ADMIN",
    "POST, /payment-reconciliations,      PAYMENT_ADMIN",
  })
  void protectedEndpointsAllowOnlyTheRightRoles(String method, String path, String allowed) {
    assertThat(status(method, path, null)).as("no token").isEqualTo(401);
    for (Role role : Role.values()) {
      int status = status(method, path, role);
      if (List.of(allowed.split(" ")).contains(role.name())) {
        assertThat(status).as(role.name()).isNotIn(400, 401, 403, 500);
      } else {
        assertThat(status).as(role.name()).isEqualTo(403);
      }
    }
  }

  @Test
  void usersSeeTheirOwnAccountOnlyWhenSignedIn() {
    assertThat(status("GET", "/users/me", null)).isEqualTo(401);
    assertThat(status("GET", "/users/me", Role.CUSTOMER)).isNotIn(401, 403, 500);
    assertThat(status("POST", "/users/me/password", null)).isEqualTo(401);
  }

  private int status(String method, String path, Role role) {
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
    if (role != null) {
      var permissions = role.permissions().stream().map(SimpleGrantedAuthority::new).toList();
      request = request.with(user(id).authorities(permissions));
    }
    return request.exchange().getResponse().getStatus();
  }
}
