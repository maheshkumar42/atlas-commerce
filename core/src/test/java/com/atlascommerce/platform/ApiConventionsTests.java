package com.atlascommerce.platform;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@WithMockUser
@WebMvcTest(
    controllers = ApiConventionsTests.SampleController.class,
    properties = "atlas.security.key-url=http://localhost/unused")
@Import({ApiConventionsTests.SampleController.class, SecurityConfiguration.class})
class ApiConventionsTests {

  private static final String HEADER = "X-Correlation-Id";

  @Autowired private MockMvcTester mvc;

  @Test
  void keepsAValidCorrelationId() {
    assertThat(mvc.get().uri("/sample/fail").header(HEADER, "client-id-123"))
        .hasHeader(HEADER, "client-id-123")
        .bodyJson()
        .extractingPath("$.correlationId")
        .isEqualTo("client-id-123");
  }

  @Test
  void replacesAnUnsafeCorrelationId() {
    var result = mvc.get().uri("/sample/fail").header(HEADER, "bad id\nfake log").exchange();

    assertThat(result.getResponse().getHeader(HEADER)).matches("[0-9a-f-]{36}");
  }

  @Test
  void hidesDetailsOfUnexpectedErrors() {
    assertThat(mvc.get().uri("/sample/fail"))
        .hasStatus(HttpStatus.INTERNAL_SERVER_ERROR)
        .hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        .bodyText()
        .doesNotContain("secret detail");
  }

  @ParameterizedTest
  @ValueSource(strings = {"/sample/no-connection", "/sample/lost-connection", "/sample/slow-query"})
  void aDatabaseThatIsDownIsNoBug(String path) {
    assertThat(mvc.get().uri(path))
        .hasStatus(HttpStatus.SERVICE_UNAVAILABLE)
        .hasContentType(MediaType.APPLICATION_PROBLEM_JSON)
        .bodyText()
        .doesNotContain("secret detail");
  }

  @Test
  void reportsEachInvalidField() {
    assertThat(
            mvc.post()
                .uri("/sample")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\": \"\"}"))
        .hasStatus(HttpStatus.BAD_REQUEST)
        .bodyJson()
        .extractingPath("$.errors[0].field")
        .isEqualTo("name");
  }

  @Test
  void returnsProblemDetailsForUnknownPaths() {
    assertThat(mvc.get().uri("/missing"))
        .hasStatus(HttpStatus.NOT_FOUND)
        .hasContentType(MediaType.APPLICATION_PROBLEM_JSON);
  }

  record SampleRequest(@NotBlank String name) {}

  @RestController
  static class SampleController {

    @GetMapping("/sample/no-connection")
    void noConnection() {
      throw new CannotCreateTransactionException("secret detail");
    }

    @GetMapping("/sample/lost-connection")
    void lostConnection() {
      throw new DataAccessResourceFailureException("secret detail");
    }

    @GetMapping("/sample/slow-query")
    void slowQuery() {
      throw new QueryTimeoutException("secret detail");
    }

    @GetMapping("/sample/fail")
    void fail() {
      throw new IllegalStateException("secret detail");
    }

    @PostMapping("/sample")
    void create(@Valid @RequestBody SampleRequest request) {}
  }
}
