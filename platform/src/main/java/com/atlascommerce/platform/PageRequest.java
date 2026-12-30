package com.atlascommerce.platform;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/** Which part of a list to return. Without values, it is the first 20. */
public record PageRequest(@Min(0) @Max(500) Integer page, @Min(1) @Max(100) Integer size) {

  public PageRequest {
    page = page == null ? 0 : page;
    size = size == null ? 20 : size;
  }
}
