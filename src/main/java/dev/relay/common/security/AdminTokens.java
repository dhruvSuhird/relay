package dev.relay.common.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Creates and checks the short-lived tokens (JWTs) for the admin API.
 *
 * <p>Signed with one shared key (HS256), because the same app does both. Nothing is stored, so a
 * token can't be taken back; it only expires.
 */
class AdminTokens {

  private static final Duration LIFETIME = Duration.ofMinutes(30);
  private static final String ISSUER = "relay";

  private final JwtEncoder encoder;
  private final JwtDecoder decoder;
  private final Clock clock;

  AdminTokens(byte[] key, Clock clock) {
    SecretKey secret = new SecretKeySpec(key, "HmacSHA256");
    this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(secret));
    // Naming the algorithm here refuses tokens that ask for another one, or for none.
    NimbusJwtDecoder hs256 =
        NimbusJwtDecoder.withSecretKey(secret).macAlgorithm(MacAlgorithm.HS256).build();
    hs256.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
    this.decoder = hs256;
    this.clock = clock;
  }

  AdminToken issue() {
    Instant now = clock.instant();
    Instant expiresAt = now.plus(LIFETIME);
    var claims =
        JwtClaimsSet.builder()
            .issuer(ISSUER)
            .subject("admin")
            .issuedAt(now)
            .expiresAt(expiresAt)
            .build();
    var header = JwsHeader.with(MacAlgorithm.HS256).build();
    String token = encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    return new AdminToken(token, expiresAt);
  }

  boolean isValid(String token) {
    try {
      decoder.decode(token);
      return true;
    } catch (JwtException e) {
      return false;
    }
  }
}
