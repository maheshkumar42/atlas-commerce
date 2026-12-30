package com.atlascommerce.platform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.jpa.repository.config.EnableJpaAuditing;

/** Fills in the created and updated times of entities automatically, in services that use JPA. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "jakarta.persistence.Entity")
@EnableJpaAuditing
class JpaAuditingConfiguration {}
