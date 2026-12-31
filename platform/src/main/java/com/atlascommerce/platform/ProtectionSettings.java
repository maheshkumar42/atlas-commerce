package com.atlascommerce.platform;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * How we protect ourselves from systems that do not answer.
 *
 * @param enabled only tests turn this off
 * @param lastCalls we stop calling a system when half of this many calls got no answer
 * @param pause how long we then wait before we try it again
 * @param waitingCalls how many requests can wait for one system at the same time
 */
@Validated
@ConfigurationProperties("atlas.protection")
public record ProtectionSettings(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("10") @Min(2) int lastCalls,
    @DefaultValue("10s") @NotNull Duration pause,
    @DefaultValue("40") @Min(1) int waitingCalls) {}
