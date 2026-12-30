package com.atlascommerce.orders.internal.application;

import com.atlascommerce.orders.internal.domain.Address;
import com.atlascommerce.platform.Money;
import java.util.UUID;

/**
 * A customer's request to order their cart.
 *
 * @param idempotencyKey stays the same when the client repeats the request
 * @param paymentToken stands for the customer's card
 * @param expectedTotal the total the customer saw and agreed to
 */
public record PlaceOrder(
    UUID customerId,
    UUID idempotencyKey,
    Address shippingAddress,
    String paymentToken,
    Money expectedTotal) {}
