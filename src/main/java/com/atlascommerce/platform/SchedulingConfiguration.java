package com.atlascommerce.platform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/** Turns on background jobs. Tests switch them off, so a job never runs during another test. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBooleanProperty(name = "atlas.jobs.enabled", matchIfMissing = true)
@EnableScheduling
class SchedulingConfiguration {}
