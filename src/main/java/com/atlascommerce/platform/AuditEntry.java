package com.atlascommerce.platform;

import java.time.Instant;

/**
 * One line of the audit log.
 *
 * @param actor the ID of the user who did it, or "anonymous" or "system"
 * @param subject the ID or SKU of what was changed
 * @param correlationId finds the log lines of the same request
 */
public record AuditEntry(
    long id,
    String actor,
    String action,
    String subject,
    String details,
    String correlationId,
    Instant createdAt) {}
