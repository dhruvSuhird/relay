package dev.relay.common.error;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.validation.method.ParameterErrors;
import org.springframework.validation.method.ParameterValidationResult;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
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

  @ExceptionHandler
  ProblemDetail handle(UnprocessableException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.UNPROCESSABLE_CONTENT, e.getMessage());
  }

  @ExceptionHandler
  ProblemDetail handle(PayloadTooLargeException e) {
    return ProblemDetail.forStatusAndDetail(HttpStatus.CONTENT_TOO_LARGE, e.getMessage());
  }

  @ExceptionHandler
  ResponseEntity<ProblemDetail> handle(TooManyRequestsException e) {
    // The header only allows whole seconds, and 0 would invite an immediate retry.
    long seconds = e.waitTime().toSeconds() + 1;
    return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
        .header(HttpHeaders.RETRY_AFTER, String.valueOf(seconds))
        .body(ProblemDetail.forStatusAndDetail(HttpStatus.TOO_MANY_REQUESTS, e.getMessage()));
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
    return handleExceptionInternal(
        e, invalidRequest(toInvalidFields(e.getFieldErrors())), headers, status, request);
  }

  /** Used instead of the method above when a controller method also has rules on a header. */
  @Override
  protected ResponseEntity<Object> handleHandlerMethodValidationException(
      HandlerMethodValidationException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    List<InvalidField> errors = new ArrayList<>();
    for (ParameterValidationResult result : e.getParameterValidationResults()) {
      if (result instanceof ParameterErrors body) {
        errors.addAll(toInvalidFields(body.getFieldErrors()));
      } else {
        String name = nameOf(result.getMethodParameter());
        result
            .getResolvableErrors()
            .forEach(error -> errors.add(new InvalidField(name, error.getDefaultMessage())));
      }
    }
    return handleExceptionInternal(e, invalidRequest(errors), headers, status, request);
  }

  @Override
  protected ResponseEntity<Object> handleServletRequestBindingException(
      ServletRequestBindingException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    if (e instanceof MissingRequestHeaderException missing) {
      var error = new InvalidField(missing.getHeaderName(), "header is required");
      return handleExceptionInternal(e, invalidRequest(List.of(error)), headers, status, request);
    }
    return super.handleServletRequestBindingException(e, headers, status, request);
  }

  /** The size limit is hit while the JSON is being read, so it arrives wrapped in a read error. */
  @Override
  protected ResponseEntity<Object> handleHttpMessageNotReadable(
      HttpMessageNotReadableException e,
      HttpHeaders headers,
      HttpStatusCode status,
      WebRequest request) {
    for (Throwable cause = e.getCause(); cause != null; cause = cause.getCause()) {
      if (cause instanceof PayloadTooLargeException tooLarge) {
        return handleExceptionInternal(
            e, handle(tooLarge), headers, HttpStatus.CONTENT_TOO_LARGE, request);
      }
    }
    return super.handleHttpMessageNotReadable(e, headers, status, request);
  }

  private static String nameOf(MethodParameter parameter) {
    RequestHeader header = parameter.getParameterAnnotation(RequestHeader.class);
    return header != null ? header.name() : parameter.getParameterName();
  }

  private static List<InvalidField> toInvalidFields(List<FieldError> errors) {
    return errors.stream()
        .map(error -> new InvalidField(error.getField(), messageOf(error)))
        .sorted(Comparator.comparing(InvalidField::field))
        .toList();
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
