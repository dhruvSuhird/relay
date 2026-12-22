package dev.relay.common.error;

/** The resource doesn't exist, or belongs to another tenant. Becomes a 404 response. */
public class NotFoundException extends RuntimeException {

  public NotFoundException(String resource) {
    super(resource + " not found");
  }
}
