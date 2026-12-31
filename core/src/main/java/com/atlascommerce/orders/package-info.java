/** Orders, and the coordination of stock, payment and delivery. */
@org.springframework.modulith.ApplicationModule(
    allowedDependencies = {"cart", "inventory", "payments", "fulfillment", "platform"})
package com.atlascommerce.orders;
