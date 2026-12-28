package com.atlascommerce.catalog.internal.application;

import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;

final class Constraints {

  private Constraints() {}

  /** Tells whether saving failed because of this specific database constraint. */
  static boolean isViolated(String constraint, DataIntegrityViolationException exception) {
    return exception.getCause() instanceof ConstraintViolationException violation
        && constraint.equals(violation.getConstraintName());
  }
}
