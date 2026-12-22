package dev.relay.common.error;

import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

/**
 * Turns every failure into an RFC 7807 problem response. The base class covers Spring MVC's own
 * exceptions, such as unreadable JSON or an unsupported method.
 */
@RestControllerAdvice
class GlobalExceptionHandler extends ResponseEntityExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  record InvalidField(String field, String message) {}

  @ExceptionHandler
  ProblemDetail handle(NotFoundException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
  }

  @ExceptionHandler
  ProblemDetail handle(ConflictException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
  }

  @ExceptionHandler
  ProblemDetail handle(InvalidFieldException e) {
    return invalidRequest(List.of(new InvalidField(e.field(), e.getMessage())));
  }

  /** One answer for every kind of bad key, so callers can't learn which part was wrong. */
  @ExceptionHandler
  ResponseEntity<ProblemDetail> handle(AuthenticationException e) {
    return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
        .header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
        .body(
            ProblemDetail.forStatusAndDetail(
                HttpStatus.UNAUTHORIZED, "A valid API key is required"));
  }

  @ExceptionHandler
  ProblemDetail handle(AccessDeniedException e) {
    return ProblemDetail.forStatusAndDetail(
        HttpStatus.FORBIDDEN, "This key is not allowed to do that");
  }

  @ExceptionHandler
  ProblemDetail handle(Exception e) {
    log.error("Unhandled exception", e);
    return ProblemDetail.forStatusAndDetail(
        HttpStatus.INTERNAL_SERVER_ERROR, "Something went wrong");
  }

  @Override
  protected ResponseEntity<Object> handleMethodArgumentNotValid(
      MethodArgumentNotValidException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<InvalidField> errors =
        e.getFieldErrors().stream()
            .map(error -> new InvalidField(error.getField(), messageOf(error)))
            .sorted(Comparator.comparing(InvalidField::field))
            .toList();
    return handleExceptionInternal(e, invalidRequest(errors), headers, status, request);
  }

  private static String messageOf(FieldError error) {
    return error.isBindingFailure() ? "has the wrong type" : error.getDefaultMessage();
  }

  private static ProblemDetail invalidRequest(List<InvalidField> errors) {
    ProblemDetail problem =
        ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "The request is invalid");
    problem.setProperty("errors", errors);
    return problem;
  }
}
