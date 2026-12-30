package com.atlascommerce.inventory.internal.domain;

import com.atlascommerce.platform.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

/** A place that holds stock. An inactive warehouse keeps its stock but receives no more. */
@Entity
@Table(schema = "inventory", name = "warehouse")
public class Warehouse extends BaseEntity {

  public static final String CODE_FORMAT = "[A-Z0-9][A-Z0-9-]{1,19}";

  @Column(nullable = false, updatable = false, length = 20)
  private String code;

  @Column(nullable = false, length = 100)
  private String name;

  @Column(nullable = false)
  private boolean active;

  /** Required by JPA. */
  protected Warehouse() {}

  public Warehouse(String code, String name) {
    if (!code.matches(CODE_FORMAT)) {
      throw new IllegalArgumentException("Invalid warehouse code: " + code);
    }
    this.code = code;
    this.active = true;
    rename(name);
  }

  public void rename(String newName) {
    this.name = newName.strip();
  }

  public void activate() {
    this.active = true;
  }

  public void deactivate() {
    this.active = false;
  }

  public String getCode() {
    return code;
  }

  public String getName() {
    return name;
  }

  public boolean isActive() {
    return active;
  }
}
