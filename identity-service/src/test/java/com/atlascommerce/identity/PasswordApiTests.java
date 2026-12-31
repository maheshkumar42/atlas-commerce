package com.atlascommerce.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import com.atlascommerce.FakeMailSender;
import com.atlascommerce.IdentityServiceTestConfiguration;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.assertj.MockMvcTester;
import org.springframework.test.web.servlet.assertj.MvcTestResult;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
@Import(IdentityServiceTestConfiguration.class)
class PasswordApiTests {

  private static final String OLD = "correct horse battery";
  private static final String NEW = "another long password";
  private static final Pattern CODE = Pattern.compile("[0-9a-f-]{36}\\.[\\w-]{43}");

  @Autowired private MockMvcTester mvc;
  @Autowired private FakeMailSender mail;
  @Autowired private JdbcClient jdbc;
  @Autowired private TransactionTemplate transaction;

  private final String email = "user-" + UUID.randomUUID() + "@example.com";
  private String userId;

  @BeforeEach
  void register() {
    String body = "{\"email\": \"%s\", \"password\": \"%s\"}".formatted(email, OLD);
    userId = read(post("/auth/register", body, null), "$.id");
  }

  @Test
  void changingThePasswordEndsEveryLogin() throws Exception {
    var phone = login(OLD);
    var laptop = login(OLD);

    assertThat(change(read(laptop, "$.accessToken"), OLD, NEW)).hasStatus(HttpStatus.NO_CONTENT);

    assertThat(refresh(phone)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(refresh(laptop)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(login(OLD)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(login(NEW)).hasStatusOk();
    assertThat(mail.next(email).getSubject()).isEqualTo("Your password was changed");
  }

  /**
   * Otherwise, someone who knows the old password could keep a login that the change should end.
   */
  @Test
  void aLoginDuringAPasswordChangeCannotUseTheOldPassword() throws Exception {
    try (var executor = Executors.newSingleThreadExecutor()) {
      var login =
          transaction.execute(status -> {
            jdbc.sql("UPDATE identity.user_account SET password_hash = 'new' WHERE id = ?::uuid")
                .param(userId)
                .update();
            var running = executor.submit(() -> login(OLD));
            // The login still sees the old password, and then waits for this transaction.
            assertThatThrownBy(() -> running.get(1, TimeUnit.SECONDS))
                .isInstanceOf(TimeoutException.class);
            return running;
          });
      assertThat(login.get()).hasStatus(HttpStatus.UNAUTHORIZED);
    }
  }

  @Test
  void aStolenAccessTokenIsNotEnoughToChangeThePassword() {
    String token = read(login(OLD), "$.accessToken");

    assertThat(change(token, "wrong password", NEW)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(change(token, OLD, "short")).hasStatus(HttpStatus.BAD_REQUEST);
    assertThat(login(OLD)).hasStatusOk();
  }

  @Test
  void aResetCodeWorksOnceAndEndsEveryLogin() throws Exception {
    var before = login(OLD);
    String code = requestCode();

    assertThat(reset(code, NEW)).hasStatus(HttpStatus.NO_CONTENT);

    assertThat(reset(code, "a third long password")).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(refresh(before)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(login(OLD)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(login(NEW)).hasStatusOk();
    assertThat(mail.next(email).getSubject()).isEqualTo("Your password was changed");
  }

  @RepeatedTest(5)
  void aResetCodeWorksOnlyOnceEvenAtTheSameTime() throws Exception {
    String code = requestCode();
    var ready = new CyclicBarrier(5);
    Callable<Integer> reset =
        () -> {
          ready.await();
          return reset(code, NEW).getResponse().getStatus();
        };

    try (var executor = Executors.newFixedThreadPool(5)) {
      var statuses = new ArrayList<Integer>();
      for (var result : executor.invokeAll(Collections.nCopies(5, reset))) {
        statuses.add(result.get());
      }
      assertThat(statuses).containsExactlyInAnyOrder(204, 401, 401, 401, 401);
    }
  }

  @Test
  void expiredAndForgedCodesAreRejected() throws Exception {
    String code = requestCode();
    String forged = userId + "." + "A".repeat(43);
    assertThat(reset(forged, NEW)).hasStatus(HttpStatus.UNAUTHORIZED);
    assertThat(reset("nonsense", NEW)).hasStatus(HttpStatus.UNAUTHORIZED);

    jdbc.sql(
            "UPDATE identity.password_reset SET expires_at = now() - interval '1 minute' WHERE user_id = ?::uuid")
        .param(userId)
        .update();

    assertThat(reset(code, NEW)).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void anOlderCodeStopsWorkingWhenThePasswordChanges() throws Exception {
    String code = requestCode();
    change(read(login(OLD), "$.accessToken"), OLD, NEW);

    assertThat(reset(code, OLD)).hasStatus(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void askingForACodeDoesNotRevealAccountsOrFillAnInbox() throws Exception {
    String unknownEmail = "unknown-" + email;
    var unknown = askForCode(unknownEmail);
    var known = askForCode(email);

    assertThat(unknown).hasStatus(HttpStatus.ACCEPTED);
    assertThat(known).hasStatus(HttpStatus.ACCEPTED);
    assertThat(unknown.getResponse().getContentAsString())
        .isEqualTo(known.getResponse().getContentAsString());
    mail.next(email);

    // Too soon for another one. The email about the change is the next that arrives.
    askForCode(email);
    Thread.sleep(300);
    change(read(login(OLD), "$.accessToken"), OLD, NEW);
    assertThat(mail.next(email).getSubject()).isEqualTo("Your password was changed");
    assertThat(mail.isEmpty(unknownEmail)).isTrue();
  }

  /** An error would reveal that the account exists. */
  @Test
  @ExtendWith(OutputCaptureExtension.class)
  void aBrokenMailServerDoesNotRevealAccounts(CapturedOutput output) {
    mail.setBroken(true);
    try {
      assertThat(askForCode(email)).hasStatus(HttpStatus.ACCEPTED);
      assertThat(askForCode("nobody-" + email)).hasStatus(HttpStatus.ACCEPTED);
      // We send it in the background.
      await().until(() -> output.toString().contains("Could not send"));
      assertThat(output.toString().lines())
          .filteredOn(line -> line.contains("Could not send"))
          .isNotEmpty()
          .noneMatch(line -> line.contains(email));
    } finally {
      mail.setBroken(false);
    }
  }

  @Test
  void passwordGuessingIsBlockedUntilThePasswordIsReset() throws Exception {
    for (int i = 0; i < 10; i++) {
      assertThat(login("wrong password " + i)).hasStatus(HttpStatus.UNAUTHORIZED);
    }

    var blocked = login(OLD);
    assertThat(blocked).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
    assertThat(Integer.parseInt(blocked.getResponse().getHeader("Retry-After")))
        .isBetween(800, 900);
    assertThat(auditCount("login.blocked")).isEqualTo(1);
    login(OLD);
    assertThat(auditCount("login.blocked")).isEqualTo(1);

    assertThat(reset(requestCode(), NEW)).hasStatus(HttpStatus.NO_CONTENT);
    assertThat(login(NEW)).hasStatusOk();
  }

  @Test
  void unknownEmailsAreBlockedInTheSameWay() {
    String unknown = "unknown-" + email;
    for (int i = 0; i < 10; i++) {
      assertThat(login(unknown, OLD)).hasStatus(HttpStatus.UNAUTHORIZED);
    }
    assertThat(login(unknown, OLD)).hasStatus(HttpStatus.TOO_MANY_REQUESTS);
  }

  @Test
  void aBlockEndsAfterItsPeriodAndACorrectPasswordResetsTheCount() {
    for (int i = 0; i < 11; i++) {
      login("wrong password");
    }
    jdbc.sql("UPDATE identity.login_attempt SET started_at = started_at - interval '15 minutes'")
        .update();

    for (int round = 0; round < 2; round++) {
      for (int i = 0; i < 9; i++) {
        assertThat(login("wrong password")).hasStatus(HttpStatus.UNAUTHORIZED);
      }
      assertThat(login(OLD)).hasStatusOk();
    }
  }

  @Test
  void parallelGuessesAreAllCounted() throws Exception {
    var ready = new CyclicBarrier(20);
    Callable<Integer> guess =
        () -> {
          ready.await();
          return login("wrong password").getResponse().getStatus();
        };

    try (var executor = Executors.newFixedThreadPool(20)) {
      int checked = 0;
      for (var result : executor.invokeAll(Collections.nCopies(20, guess))) {
        checked += result.get() == 401 ? 1 : 0;
      }
      assertThat(checked).isEqualTo(10);
    }
  }

  private int auditCount(String action) {
    return jdbc.sql("SELECT count(*) FROM platform.audit_entry WHERE action = ? AND subject = ?")
        .param(action)
        .param(userId)
        .query(Integer.class)
        .single();
  }

  private String requestCode() throws Exception {
    assertThat(askForCode(email.toUpperCase())).hasStatus(HttpStatus.ACCEPTED);
    var matcher = CODE.matcher(mail.next(email).getText());
    assertThat(matcher.find()).isTrue();
    return matcher.group();
  }

  private MvcTestResult askForCode(String email) {
    return post("/auth/password-reset", "{\"email\": \"%s\"}".formatted(email), null);
  }

  private MvcTestResult reset(String code, String password) {
    String body = "{\"code\": \"%s\", \"newPassword\": \"%s\"}".formatted(code, password);
    return post("/auth/password-reset/confirm", body, null);
  }

  private MvcTestResult change(String accessToken, String current, String password) {
    String body =
        "{\"currentPassword\": \"%s\", \"newPassword\": \"%s\"}".formatted(current, password);
    return post("/users/me/password", body, accessToken);
  }

  private MvcTestResult login(String password) {
    return login(email, password);
  }

  private MvcTestResult login(String email, String password) {
    String body = "{\"email\": \"%s\", \"password\": \"%s\"}".formatted(email, password);
    return post("/auth/login", body, null);
  }

  private MvcTestResult refresh(MvcTestResult login) {
    String token = read(login, "$.refreshToken");
    return post("/auth/refresh", "{\"refreshToken\": \"%s\"}".formatted(token), null);
  }

  private MvcTestResult post(String path, String body, String accessToken) {
    var request =
        mvc.post().uri("/api/v1" + path).contentType(MediaType.APPLICATION_JSON).content(body);
    if (accessToken != null) {
      request = request.header("Authorization", "Bearer " + accessToken);
    }
    return request.exchange();
  }

  private static String read(MvcTestResult result, String path) {
    try {
      return JsonPath.read(result.getResponse().getContentAsString(), path);
    } catch (java.io.UnsupportedEncodingException e) {
      throw new IllegalStateException(e);
    }
  }
}
