package dev.relay.endpoint;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import jakarta.validation.ReportAsSingleViolation;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** An event type name such as {@code order.created}. */
@NotNull
@Size(max = 100)
@Pattern(regexp = "[a-z0-9_]+(\\.[a-z0-9_]+)*")
@ReportAsSingleViolation
@Constraint(validatedBy = {})
@Target(ElementType.TYPE_USE)
@Retention(RetentionPolicy.RUNTIME)
@interface EventType {

  String message() default
      "must be lowercase words separated by dots, such as order.created, up to 100 characters";

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};
}
