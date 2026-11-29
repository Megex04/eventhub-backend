package com.eventhub.testsupport;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

/**
 * Signed JWTs shaped like the ones Keycloak issues, so the tests go through the real decoder
 * instead of a mocked principal. Two families:
 *
 * <ul>
 *   <li><b>customers</b> (booking, notification): a UUID subject and no role claim, because anybody
 *       authenticated may use those services;
 *   <li><b>roles</b> (catalog): roles under {@code realm_access.roles}, converted by the service.
 * </ul>
 */
public final class TestTokens {

  public static final String ORGANIZER_ROLE = "ORGANIZER";

  /** Shared secret of the test issuer: {@link #jwtDecoder()} verifies what this class signs. */
  public static final SecretKey TOKEN_KEY =
      new SecretKeySpec("integration-tests-only-signing-key-32b!".getBytes(), "HmacSHA256");

  private static final JwtEncoder ENCODER = encoderFor(TOKEN_KEY);

  private TestTokens() {}

  /** Validates signature and expiry like production, minus the call to the issuer's JWKS. */
  public static JwtDecoder jwtDecoder() {
    return NimbusJwtDecoder.withSecretKey(TOKEN_KEY).macAlgorithm(MacAlgorithm.HS256).build();
  }

  /** The same check for a reactive resource server (WebFlux). */
  public static ReactiveJwtDecoder reactiveJwtDecoder() {
    return NimbusReactiveJwtDecoder.withSecretKey(TOKEN_KEY)
        .macAlgorithm(MacAlgorithm.HS256)
        .build();
  }

  // ---- customers: no role claim ----

  public static String forUser(UUID userId) {
    return signed(ENCODER, userId.toString(), null, Duration.ofMinutes(15));
  }

  /** A token that stays valid for {@code lifetime} only (to test what happens when it expires). */
  public static String forUser(UUID userId, Duration lifetime) {
    return signed(ENCODER, userId.toString(), null, lifetime);
  }

  /** Valid signature, but the subject is not a UUID: it cannot own anything. */
  public static String withSubject(String subject) {
    return signed(ENCODER, subject, null, Duration.ofMinutes(15));
  }

  public static String expired(UUID userId) {
    return signed(ENCODER, userId.toString(), null, Duration.ofMinutes(-5));
  }

  public static String signedWithUntrustedKey(UUID userId) {
    return signed(untrustedEncoder(), userId.toString(), null, Duration.ofMinutes(15));
  }

  // ---- roles: realm_access.roles ----

  public static String organizer(String subject) {
    return signed(ENCODER, subject, List.of(ORGANIZER_ROLE), Duration.ofMinutes(15));
  }

  /** The ADMIN role only: it operates the platform but is not an organizer. */
  public static String admin(String subject) {
    return signed(ENCODER, subject, List.of("ADMIN"), Duration.ofMinutes(15));
  }

  /** Authenticated but without the ORGANIZER role. */
  public static String attendee(String subject) {
    return signed(ENCODER, subject, List.of(), Duration.ofMinutes(15));
  }

  public static String expiredOrganizer(String subject) {
    return signed(ENCODER, subject, List.of(ORGANIZER_ROLE), Duration.ofMinutes(-5));
  }

  /** Same claims as a valid organizer token, but signed with a key the service does not trust. */
  public static String organizerSignedWithUntrustedKey(String subject) {
    return signed(untrustedEncoder(), subject, List.of(ORGANIZER_ROLE), Duration.ofMinutes(15));
  }

  private static JwtEncoder untrustedEncoder() {
    return encoderFor(
        new SecretKeySpec("a-different-key-the-service-ignores!".getBytes(), "HmacSHA256"));
  }

  private static JwtEncoder encoderFor(SecretKey key) {
    return new NimbusJwtEncoder(new ImmutableSecret<>(key));
  }

  /** {@code roles == null} means no {@code realm_access} claim at all. */
  private static String signed(
      JwtEncoder encoder, String subject, List<String> roles, Duration lifetime) {
    Instant now = Instant.now();
    JwtClaimsSet.Builder claims =
        JwtClaimsSet.builder()
            .issuer("http://keycloak.test/realms/eventhub")
            .subject(subject)
            .issuedAt(now.minus(Duration.ofMinutes(10)))
            .expiresAt(now.plus(lifetime));
    if (roles != null) {
      claims.claim("realm_access", Map.of("roles", roles));
    }
    JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
    return encoder.encode(JwtEncoderParameters.from(header, claims.build())).getTokenValue();
  }
}
