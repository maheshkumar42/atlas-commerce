package com.atlascommerce;

import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.springframework.mail.MailSendException;
import org.springframework.mail.MailSender;
import org.springframework.mail.SimpleMailMessage;

/** Keeps emails in memory, so tests can read them. It can also pretend to be broken. */
public class FakeMailSender implements MailSender {

  private final Map<String, BlockingQueue<SimpleMailMessage>> inboxes = new ConcurrentHashMap<>();

  private volatile boolean broken;

  public void setBroken(boolean broken) {
    this.broken = broken;
  }

  @Override
  public void send(SimpleMailMessage... messages) {
    if (broken) {
      throw new MailSendException("Cannot send to " + messages[0].getTo()[0]);
    }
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
