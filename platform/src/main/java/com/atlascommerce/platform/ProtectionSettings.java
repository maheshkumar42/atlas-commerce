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
 * @param window we stop calling a system when half of the calls in this time got no answer. Longer
 *     than a short hiccup, during which many calls can fail at once
 * @param minimumCalls fewer calls in this time say nothing
 * @param pause how long we then wait before we try it again
 * @param waitingCalls how many requests can wait for one copy of a system at the same time
 */
@Validated
@ConfigurationProperties("atlas.protection")
public record ProtectionSettings(
    @DefaultValue("true") boolean enabled,
    @DefaultValue("10s") @NotNull Duration window,
    @DefaultValue("5") @Min(2) int minimumCalls,
    @DefaultValue("5s") @NotNull Duration pause,
    @DefaultValue("40") @Min(1) int waitingCalls) {}
