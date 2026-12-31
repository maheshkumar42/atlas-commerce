package com.atlascommerce.platform;

/**
 * Who may call an endpoint. Every endpoint must use one of these with {@code @PreAuthorize}.
 *
 * <p>The identity module decides which roles have which permissions.
 */
public final class Access {

  public static final String PUBLIC = "permitAll()";
  public static final String SIGNED_IN = "isAuthenticated()";
  public static final String SHOP = "hasAuthority('orders:place')";
  public static final String MANAGE_ORDERS = "hasAuthority('orders:manage')";
  public static final String MANAGE_PAYMENTS = "hasAuthority('payments:manage')";
  public static final String MANAGE_CATALOG = "hasAuthority('catalog:manage')";
  public static final String READ_STOCK = "hasAuthority('stock:read')";
  public static final String MANAGE_STOCK = "hasAuthority('stock:manage')";
  public static final String MANAGE_SHIPMENTS = "hasAuthority('shipments:manage')";
  public static final String MANAGE_USERS = "hasAuthority('users:manage')";
  public static final String READ_REPORTS = "hasAuthority('reports:read')";
  public static final String MANAGE_EVENTS = "hasAuthority('events:manage')";

  /** Only services have these seven. */
  public static final String RESERVE_STOCK = "hasAuthority('stock:reserve')";

  public static final String COPY_STOCK = "hasAuthority('stock:copy')";

  public static final String READ_PRODUCTS = "hasAuthority('products:read')";

  public static final String PROCESS_SHIPMENTS = "hasAuthority('shipments:process')";

  public static final String PROCESS_PAYMENTS = "hasAuthority('payments:process')";

  public static final String READ_CUSTOMERS = "hasAuthority('customers:read')";

  public static final String TRACK_SHIPMENTS = "hasAuthority('shipments:track')";
  public static final String READ_AUDIT_LOG = "hasAuthority('audit:read')";

  private Access() {}
}
