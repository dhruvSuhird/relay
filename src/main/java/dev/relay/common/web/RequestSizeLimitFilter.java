package dev.relay.common.web;

import dev.relay.common.error.PayloadTooLargeException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Refuses request bodies over 256 KB, because Tomcat has no limit for JSON and would read any size
 * into memory. The declared length is checked first; the bytes are also counted while reading,
 * because a chunked request doesn't declare one.
 */
@Component
class RequestSizeLimitFilter extends OncePerRequestFilter {

  static final int MAX_BYTES = 256 * 1024;

  private final HandlerExceptionResolver exceptionResolver;

  RequestSizeLimitFilter(
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
    this.exceptionResolver = exceptionResolver;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (request.getContentLengthLong() > MAX_BYTES) {
      exceptionResolver.resolveException(
          request, response, null, new PayloadTooLargeException(MAX_BYTES));
      return;
    }
    chain.doFilter(new LimitedRequest(request), response);
  }

  private static class LimitedRequest extends HttpServletRequestWrapper {

    LimitedRequest(HttpServletRequest request) {
      super(request);
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
      return new LimitedInputStream(super.getInputStream());
    }
  }

  private static class LimitedInputStream extends ServletInputStream {

    private final ServletInputStream delegate;
    private int bytesRead;

    LimitedInputStream(ServletInputStream delegate) {
      this.delegate = delegate;
    }

    @Override
    public int read() throws IOException {
      int value = delegate.read();
      if (value != -1) {
        count(1);
      }
      return value;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int read = delegate.read(buffer, offset, length);
      if (read > 0) {
        count(read);
      }
      return read;
    }

    private void count(int bytes) {
      bytesRead += bytes;
      if (bytesRead > MAX_BYTES) {
        throw new PayloadTooLargeException(MAX_BYTES);
      }
    }

    @Override
    public boolean isFinished() {
      return delegate.isFinished();
    }

    @Override
    public boolean isReady() {
      return delegate.isReady();
    }

    @Override
    public void setReadListener(ReadListener listener) {
      delegate.setReadListener(listener);
    }
  }
}
