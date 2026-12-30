package com.atlascommerce.fulfillment;

import jakarta.persistence.Embeddable;

/** A product to put into the parcel. */
@Embeddable
public record ShipmentItem(String sku, String name, int quantity) {}
