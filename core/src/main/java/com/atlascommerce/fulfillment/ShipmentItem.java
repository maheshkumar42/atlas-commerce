package com.atlascommerce.fulfillment;

/** A product to put into the parcel. */
public record ShipmentItem(String sku, String name, int quantity) {}
