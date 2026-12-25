package dev.relay.common.security;

import dev.relay.common.config.RelayProperties;
import jakarta.servlet.DispatcherType;
import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.security.autoconfigure.actuate.web.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.AuthorizationFilter;
import org.springframework.web.servlet.HandlerExceptionResolver;

/**
 * Four filter chains, tried in order. Each accepts one kind of key or token, so none of them can
 * ever work on the others' URLs.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

  private static final String ADMIN = "PLATFORM_ADMIN";
  private static final String OWNER = "TENANT_OWNER";
  private static final String VIEWER = "TENANT_VIEWER";

  private final HandlerExceptionResolver exceptionResolver;

  SecurityConfig(
      @Qualifier("handlerExceptionResolver") HandlerExceptionResolver exceptionResolver) {
    this.exceptionResolver = exceptionResolver;
  }

  @Bean
  AdminTokens adminTokens(RelayProperties properties, Clock clock) {
    return new AdminTokens(properties.jwtKeyBytes(), clock);
  }

  @Bean
  @Order(1)
  SecurityFilterChain adminKeyChain(HttpSecurity http, AdminKeyVerifier adminKeys)
      throws Exception {
    return adminOnly(http.securityMatcher("/admin/token"), adminKeys::isAdminKey);
  }

  @Bean
  @Order(2)
  SecurityFilterChain adminChain(HttpSecurity http, AdminTokens tokens) throws Exception {
    return adminOnly(http.securityMatcher("/admin/**"), tokens::isValid);
  }

  private SecurityFilterChain adminOnly(HttpSecurity http, Predicate<String> isValid)
      throws Exception {
    return stateless(http)
        .addFilterBefore(
            bearerKeys(key ->
                isValid.test(key) ? Optional.of(signedIn("admin", ADMIN)) : Optional.empty()),
            AuthorizationFilter.class)
        .authorizeHttpRequests(rules -> rules.anyRequest().hasRole(ADMIN))
        .build();
  }

  @Bean
  @Order(3)
  SecurityFilterChain tenantChain(HttpSecurity http, TenantAuthenticator tenants) throws Exception {
    return stateless(http.securityMatcher("/v1/**"))
        .addFilterBefore(
            bearerKeys(key ->
                tenants.authenticate(key).map(principal -> signedIn(principal, principal.role()))),
            AuthorizationFilter.class)
        // Viewers get a short list, so a new URL is closed to them until someone adds it here.
        .authorizeHttpRequests(rules ->
            rules
                .requestMatchers(
                    HttpMethod.GET,
                    "/v1/endpoints",
                    "/v1/endpoints/*",
                    "/v1/endpoints/*/diagnosis",
                    "/v1/deliveries",
                    "/v1/deliveries/*/attempts")
                .hasAnyRole(OWNER, VIEWER)
                .anyRequest()
                .hasRole(OWNER))
        .build();
  }

  /** Everything else is closed, so a new URL is private until someone opens it on purpose. */
  @Bean
  @Order(4)
  SecurityFilterChain defaultChain(HttpSecurity http) throws Exception {
    return stateless(http)
        .authorizeHttpRequests(rules ->
            rules
                .dispatcherTypeMatchers(DispatcherType.ERROR)
                .permitAll()
                // Only matches on the management port, which isn't public.
                .requestMatchers(EndpointRequest.to("health", "prometheus"))
                .permitAll()
                .anyRequest()
                .denyAll())
        .build();
  }

  /**
   * CSRF protection is off because it guards cookies, and Relay only accepts a header that browsers
   * never add on their own.
   */
  private HttpSecurity stateless(HttpSecurity http) throws Exception {
    return http.csrf(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        // Security fails before any controller runs, so hand its errors to the same handler.
        .exceptionHandling(errors ->
            errors
                .authenticationEntryPoint((request, response, e) ->
                    exceptionResolver.resolveException(request, response, null, e))
                .accessDeniedHandler((request, response, e) ->
                    exceptionResolver.resolveException(request, response, null, e)));
  }

  private static BearerKeyFilter bearerKeys(
      Function<String, Optional<Authentication>> authenticator) {
    return new BearerKeyFilter(authenticator);
  }

  private static Authentication signedIn(Object principal, String role) {
    return UsernamePasswordAuthenticationToken.authenticated(
        principal, null, List.of(new SimpleGrantedAuthority("ROLE_" + role)));
  }
}
