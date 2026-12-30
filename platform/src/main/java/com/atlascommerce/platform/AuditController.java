package com.atlascommerce.platform;

import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@PreAuthorize(Access.READ_AUDIT_LOG)
@RequestMapping("${atlas.service-path}/audit-entries")
class AuditController {

  private final AuditLog audit;

  AuditController(AuditLog audit) {
    this.audit = audit;
  }

  /** Returns the newest 100 entries. For older ones, pass the last ID as {@code beforeId}. */
  @GetMapping
  List<AuditEntry> find(
      @RequestParam(required = false) String actor,
      @RequestParam(required = false) String subject,
      @RequestParam(defaultValue = "" + Long.MAX_VALUE) long beforeId) {
    return audit.find(actor, subject, beforeId);
  }
}
