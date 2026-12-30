package com.atlascommerce.fulfillment;

import java.util.List;
import java.util.UUID;

/** What to send, from where and to whom. */
public record ShipmentRequest(
    UUID orderId, UUID warehouseId, List<ShipmentItem> items, DeliveryAddress address) {}
