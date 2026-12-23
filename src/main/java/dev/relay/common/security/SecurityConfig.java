package dev.relay.common.security;

import jakarta.servlet.DispatcherType;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.beans.factory.annotation.Qualifier;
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
 * Three filter chains, tried in order. Admin and tenant keys are checked by different chains, so
 * one kind of key can never work on the other's URLs.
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
  @Order(1)
  SecurityFilterChain adminChain(HttpSecurity http, AdminKeyVerifier adminKeys) throws Exception {
    return stateless(http.securityMatcher("/admin/**"))
        .addFilterBefore(
            bearerKeys(key ->
                adminKeys.isAdminKey(key)
                    ? Optional.of(signedIn("admin", ADMIN))
                    : Optional.empty()),
            AuthorizationFilter.class)
        .authorizeHttpRequests(rules -> rules.anyRequest().hasRole(ADMIN))
        .build();
  }

  @Bean
  @Order(2)
  SecurityFilterChain tenantChain(HttpSecurity http, TenantAuthenticator tenants) throws Exception {
    return stateless(http.securityMatcher("/v1/**"))
        .addFilterBefore(
            bearerKeys(key ->
                tenants.authenticate(key).map(principal -> signedIn(principal, principal.role()))),
            AuthorizationFilter.class)
        // Viewers get a short list, so a new URL is closed to them until someone adds it here.
        .authorizeHttpRequests(rules ->
            rules
                .requestMatchers(HttpMethod.GET, "/v1/endpoints/**", "/v1/deliveries/**")
                .hasAnyRole(OWNER, VIEWER)
                .anyRequest()
                .hasRole(OWNER))
        .build();
  }

  /** Everything else is closed, so a new URL is private until someone opens it on purpose. */
  @Bean
  @Order(3)
  SecurityFilterChain defaultChain(HttpSecurity http) throws Exception {
    return stateless(http)
        .authorizeHttpRequests(rules ->
            rules
                .dispatcherTypeMatchers(DispatcherType.ERROR)
                .permitAll()
                .requestMatchers("/actuator/health")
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
