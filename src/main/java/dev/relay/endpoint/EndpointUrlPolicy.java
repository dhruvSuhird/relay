package dev.relay.endpoint;

import dev.relay.common.error.InvalidFieldException;
import java.net.URI;
import java.net.URISyntaxException;

/**
 * Decides which subscriber URLs may be registered.
 *
 * <p>This can't stop a hostname that resolves to a private address, because DNS can change after
 * registration. That check has to happen when connecting, in the delivery worker.
 */
class EndpointUrlPolicy {

  private static final int MAX_PORT = 65_535;

  private final boolean allowHttp;

  EndpointUrlPolicy(boolean allowHttp) {
    this.allowHttp = allowHttp;
  }

  void check(String url) {
    URI uri = parse(url);
    boolean allowedScheme =
        "https".equalsIgnoreCase(uri.getScheme())
            || (allowHttp && "http".equalsIgnoreCase(uri.getScheme()));
    if (!allowedScheme) {
      throw invalid(allowHttp ? "must be an http or https URL" : "must be an https URL");
    }
    if (uri.getHost() == null) {
      throw invalid("must have a valid host");
    }
    if (uri.getRawUserInfo() != null) {
      throw invalid("must not contain a username or password");
    }
    if (uri.getPort() == 0 || uri.getPort() > MAX_PORT) {
      throw invalid("must have a port between 1 and 65535");
    }
    if (uri.getRawFragment() != null) {
      throw invalid("must not contain a fragment");
    }
  }

  private static URI parse(String url) {
    try {
      return new URI(url);
    } catch (URISyntaxException e) {
      throw invalid("must be a valid URL");
    }
  }

  private static InvalidFieldException invalid(String message) {
    return new InvalidFieldException("url", message);
  }
}
