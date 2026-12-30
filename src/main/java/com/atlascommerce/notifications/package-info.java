/** Emails to customers about their orders. */
@org.springframework.modulith.ApplicationModule(
    allowedDependencies = {"orders", "payments", "fulfillment", "identity", "platform"})
package com.atlascommerce.notifications;
