package com.atlascommerce.platform;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Finds and repairs problems with events. */
@RestController
@PreAuthorize(Access.MANAGE_EVENTS)
@RequestMapping("${atlas.service-path}/events")
class EventController {

  private final EventMonitor monitor;
  private final DeadLetters deadLetters;
  private final EventReplay replay;

  EventController(EventMonitor monitor, DeadLetters deadLetters, EventReplay replay) {
    this.monitor = monitor;
    this.deadLetters = deadLetters;
    this.replay = replay;
  }

  @GetMapping("/status")
  EventMonitor.Status status() {
    return monitor.status();
  }

  /** Returns the 100 oldest events that a consumer could not handle. */
  @GetMapping("/dead-letters")
  List<DeadLetter> findDeadLetters() {
    return deadLetters.findOldest();
  }

  @PostMapping("/dead-letters/{id}/retry")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void retry(@PathVariable UUID id) {
    deadLetters.retry(id);
  }

  @DeleteMapping("/dead-letters/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  void discard(@PathVariable UUID id) {
    deadLetters.discard(id);
  }

  /** Builds a read model, such as "reporting", again from all events. Also retries dead letters. */
  @PostMapping("/read-models/{name}/rebuild")
  EventReplay.Result rebuild(@PathVariable String name) {
    return replay.rebuild(name);
  }
}
