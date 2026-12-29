package com.atlascommerce;

import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;

/** Keeps emails in memory, so tests can read them. */
public class FakeMailSender implements MailSender {

  private final Map<String, BlockingQueue<SimpleMailMessage>> inboxes = new ConcurrentHashMap<>();

  @Override
  public void send(SimpleMailMessage... messages) {
    for (var message : messages) {
      inbox(message.getTo()[0]).add(message);
    }
  }

  /** Waits for the next email, because emails are sent in the background. */
  public SimpleMailMessage next(String email) throws InterruptedException {
    var message = inbox(email).poll(10, TimeUnit.SECONDS);
    if (message == null) {
      throw new AssertionError("No email arrived");
    }
    return message;
  }

  public boolean isEmpty(String email) {
    return inbox(email).isEmpty();
  }

  private BlockingQueue<SimpleMailMessage> inbox(String email) {
    return inboxes.computeIfAbsent(email, key -> new LinkedBlockingQueue<>());
  }
}
