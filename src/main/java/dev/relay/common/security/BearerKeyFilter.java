package dev.relay.common.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Reads {@code Authorization: Bearer <key>} and records who the caller is. It never rejects a
 * request itself: with no valid key the caller stays anonymous and the access rules answer 401.
 *
 * <p>Deliberately not a Spring bean. Boot would also register it for every URL, outside the chain.
 */
class BearerKeyFilter extends OncePerRequestFilter {

  private static final String SCHEME = "Bearer ";

  private final Function<String, Optional<Authentication>> authenticator;

  BearerKeyFilter(Function<String, Optional<Authentication>> authenticator) {
    this.authenticator = authenticator;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String header = request.getHeader(HttpHeaders.AUTHORIZATION);
    if (header != null && header.regionMatches(true, 0, SCHEME, 0, SCHEME.length())) {
      authenticator.apply(header.substring(SCHEME.length()).trim()).ifPresent(this::signIn);
    }
    chain.doFilter(request, response);
  }

  private void signIn(Authentication authentication) {
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(authentication);
    SecurityContextHolder.setContext(context);
  }
}
