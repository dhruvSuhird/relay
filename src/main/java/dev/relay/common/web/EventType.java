package dev.relay.common.web;

import jakarta.validation.Constraint;
import jakarta.validation.Payload;
import jakarta.validation.ReportAsSingleViolation;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * An event type name such as {@code order.created}.
 *
 * <p>The length limit is part of the pattern so that it is checked first. The repeated group uses
 * stack space for every segment, so a huge value would otherwise overflow the stack.
 */
@NotNull
@Pattern(regexp = "(?=.{1,100}$)[a-z0-9_]+(\\.[a-z0-9_]+)*")
@ReportAsSingleViolation
@Constraint(validatedBy = {})
@Target({ElementType.FIELD, ElementType.TYPE_USE})
@Retention(RetentionPolicy.RUNTIME)
public @interface EventType {

  String message() default
      "must be lowercase words separated by dots, such as order.created, up to 100 characters";

  Class<?>[] groups() default {};

  Class<? extends Payload>[] payload() default {};
}
