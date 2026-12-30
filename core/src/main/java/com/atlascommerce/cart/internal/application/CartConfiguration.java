package com.atlascommerce.cart.internal.application;

import com.atlascommerce.cart.internal.domain.PricingRules;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/** Loads the tax and shipping settings. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PricingRules.class)
class CartConfiguration {}
