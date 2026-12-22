package dev.relay.common.web;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import jakarta.validation.ReportAsSingleViolation;
import jakarta.validation.constraints.Pattern;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** A name people read. Null is allowed, so optional fields can use it too. */
@Pattern(regexp = "(?=.*\\S)[^\\p{Cntrl}]{1,100}")
@ReportAsSingleViolation
@Constraint(validatedBy = {})
@Target({ElementType.FIELD, ElementType.PARAMETER})
@Retention(RetentionPolicy.RUNTIME)
public @interface DisplayName {

  String message() default "must be 1 to 100 characters, without control characters";

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};
}
