/** Reports for the business, built from the events of other modules. */
@org.springframework.modulith.ApplicationModule(
    allowedDependencies = {"orders", "payments", "fulfillment", "inventory", "platform"})
package com.atlascommerce.reporting;
