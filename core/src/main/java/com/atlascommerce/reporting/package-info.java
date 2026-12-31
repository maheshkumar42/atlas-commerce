/** Reports for the business, built from the events of other modules. */
@org.springframework.modulith.ApplicationModule(
    allowedDependencies = {"orders", "inventory", "platform"})
package com.atlascommerce.reporting;
