package com.atlascommerce.identity.internal.web;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.nio.charset.StandardCharsets;

/** The rules for a new password. The upper limit is the longest password bcrypt can handle. */
@Constraint(validatedBy = NewPassword.Validator.class)
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@interface NewPassword {

  String message() default "must have at least 12 characters and at most 72 bytes";

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};

  class Validator implements ConstraintValidator<NewPassword, String> {

    @Override
    public boolean isValid(String password, ConstraintValidatorContext context) {
      return password != null
          && password.length() >= 12
          && password.getBytes(StandardCharsets.UTF_8).length <= 72;
    }
  }
}
