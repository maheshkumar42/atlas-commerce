package com.atlascommerce;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;

import com.atlascommerce.platform.AuditLog;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.Test;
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
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
class AuditLogTests {

  @Autowired private MockMvcTester mvc;
  @Autowired private AuditLog audit;
  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionTemplate transaction;

  private final String manager = UUID.randomUUID().toString();
  private final String unique = UUID.randomUUID().toString().substring(0, 13).toUpperCase();

  @Test
  void showsWhoCreatedAPromotion() throws Exception {
    var created = createPromotion("P" + unique.substring(0, 8));

    String id = JsonPath.read(created.getResponse().getContentAsString(), "$.id");
    var entries = audit.find(manager, id, Long.MAX_VALUE);

    assertThat(entries).hasSize(1);
    assertThat(entries.getFirst().action()).isEqualTo("promotion.created");
    assertThat(entries.getFirst().correlationId()).isNotBlank();
  }

  @Test
  void aFailedChangeLeavesNoEntry() {
    transaction.executeWithoutResult(status -> {
      audit.record("test.failed", unique, "");
      status.setRollbackOnly();
    });

    assertThat(audit.find(null, unique, Long.MAX_VALUE)).isEmpty();
    assertThatThrownBy(() -> audit.record("test.no-transaction", unique, ""))
        .isInstanceOf(IllegalTransactionStateException.class);
  }

  @Test
  void entriesCannotBeChangedOrDeleted() {
    transaction.executeWithoutResult(status -> audit.record("test.entry", unique, ""));

    for (String sql :
        new String[] {
          "UPDATE platform.audit_entry SET actor = 'someone else'",
          "DELETE FROM platform.audit_entry",
          "TRUNCATE platform.audit_entry"
        }) {
      assertThatThrownBy(() -> jdbc.sql(sql).update())
          .hasMessageContaining("audit log cannot be changed");
    }
  }

  @Test
  void administratorsCanReadIt() {
    transaction.executeWithoutResult(status -> audit.record("test.entry", unique, ""));

    var result =
        mvc.get()
            .uri("/api/v1/audit-entries?subject=" + unique)
            .with(user("admin").authorities(new SimpleGrantedAuthority("audit:read")))
            .exchange();

    assertThat(result).hasStatus(HttpStatus.OK);
    assertThat(result).bodyJson().extractingPath("$[0].actor").isEqualTo("system");
  }

  private MvcTestResult createPromotion(String code) {
    String body =
        """
        {"code": "%s", "type": "PERCENT", "value": 10, "minimumSubtotal": 0,
         "startsAt": "2026-01-01T00:00:00Z", "endsAt": "2027-01-01T00:00:00Z"}
        """
            .formatted(code);
    var result =
        mvc.post()
            .uri("/api/v1/promotions")
            .with(user(manager).authorities(new SimpleGrantedAuthority("catalog:manage")))
            .contentType(MediaType.APPLICATION_JSON)
            .content(body)
            .exchange();
    assertThat(result).hasStatus(HttpStatus.CREATED);
    return result;
  }
}
