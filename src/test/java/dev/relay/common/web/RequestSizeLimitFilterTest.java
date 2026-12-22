package dev.relay.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.relay.common.error.PayloadTooLargeException;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestSizeLimitFilterTest {

  private final RequestSizeLimitFilter filter =
      new RequestSizeLimitFilter((request, response, handler, e) -> null);

  /** A chunked request doesn't say how long it is, so only counting can catch it. */
  @Test
  void countsBytesWhenTheLengthIsNotDeclared() throws Exception {
    FilterChain readsBody = (request, response) -> request.getInputStream().readAllBytes();

    assertThatThrownBy(() ->
            filter.doFilter(chunked(256 * 1024 + 1), new MockHttpServletResponse(), readsBody))
        .isInstanceOf(PayloadTooLargeException.class);
  }

  @Test
  void passesABodyAtTheLimitThroughUnchanged() throws Exception {
    int[] received = new int[1];
    FilterChain readsBody =
        (request, response) -> received[0] = request.getInputStream().readAllBytes().length;

    filter.doFilter(chunked(256 * 1024), new MockHttpServletResponse(), readsBody);

    assertThat(received[0]).isEqualTo(256 * 1024);
  }

  private static MockHttpServletRequest chunked(int bytes) {
    var request =
        new MockHttpServletRequest() {
          @Override
          public long getContentLengthLong() {
            return -1;
          }
        };
    request.setContent(new byte[bytes]);
    return request;
  }
}
