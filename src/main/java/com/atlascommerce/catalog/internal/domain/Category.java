package com.atlascommerce.catalog.internal.domain;

import com.atlascommerce.platform.BaseEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Table;

@Entity
@Table(schema = "catalog", name = "category")
public class Category extends BaseEntity {

  @Column(nullable = false, length = 100)
  private String name;

  /** Required by JPA. */
  protected Category() {}

  public Category(String name) {
    rename(name);
  }

  public void rename(String newName) {
    this.name = newName.strip();
  }

  public String getName() {
    return name;
  }
}
