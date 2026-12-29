package com.atlascommerce.identity.internal.application;

import com.atlascommerce.identity.internal.domain.PasswordReset;
import com.atlascommerce.identity.internal.domain.SecretToken;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

/**
 * Sends security emails.
 *
 * <p>They do not go through the notifications module, because its messages will be stored, and a
 * reset code must not be.
 */
@Component
class AccountEmails {

  private static final Logger log = LoggerFactory.getLogger(AccountEmails.class);

  private final MailSender mail;
  private final String sender;

  AccountEmails(MailSender mail, @Value("${atlas.mail.sender}") String sender) {
    this.mail = mail;
    this.sender = sender;
  }

  @Async
  public void sendResetCode(String email, SecretToken code) {
    send(
        email,
        "Reset your password",
        """
        Use this code to choose a new password. It works once, for %d minutes.

        %s

        If you did not ask for this, ignore this email. Your password stays the same.
        """
            .formatted(PasswordReset.TIME_LIMIT.toMinutes(), code.value()));
  }

  /** Warns the owner in case somebody else did it. */
  @Async
  public void sendPasswordChanged(String email) {
    send(
        email,
        "Your password was changed",
        """
        Your password was changed, and you were signed out everywhere.

        If this was not you, reset your password now.
        """);
  }

  private void send(String email, String subject, String text) {
    var message = new SimpleMailMessage();
    message.setFrom(sender);
    message.setTo(email);
    message.setSubject(subject);
    message.setText(text);
    try {
      mail.send(message);
    } catch (MailException e) {
      // Only the type, because the message of the exception can contain the email address.
      log.error("Could not send '{}': {}", subject, e.getClass().getSimpleName());
    }
  }
}
