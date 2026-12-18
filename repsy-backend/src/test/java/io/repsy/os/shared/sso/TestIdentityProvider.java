/*
 * Copyright 2026 the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.repsy.os.shared.sso;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.function.UnaryOperator;

/**
 * An OIDC identity provider for the SSO ITs (RPS-2931, as Cloud's), on 127.0.0.1: its discovery
 * document, its JWKS and a token endpoint that answers the ID token the test set with {@link
 * #nextIdToken}.
 */
public final class TestIdentityProvider implements AutoCloseable {

  public static final String CLIENT_ID = "repsy";

  private final HttpServer server;
  private final RSAKey key;
  private final RSAKey otherKey;
  private volatile String idToken = "";
  private volatile String lastAuthorization = "";

  public TestIdentityProvider() {
    try {
      this.key = new RSAKeyGenerator(2048).keyID("k1").generate();
      this.otherKey = new RSAKeyGenerator(2048).keyID("unknown").generate();
      this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    } catch (final JOSEException e) {
      throw new IllegalStateException(e);
    }

    this.server.createContext("/.well-known/openid-configuration", this::discovery);
    this.server.createContext(
        "/jwks", exchange -> answer(exchange, new JWKSet(this.key.toPublicJWK()).toString()));
    this.server.createContext("/token", this::token);
    this.server.start();
  }

  public String issuer() {
    return "http://127.0.0.1:" + this.server.getAddress().getPort();
  }

  /** The {@code Authorization} header of the last token request. */
  public String lastAuthorization() {
    return this.lastAuthorization;
  }

  /** The claims of a good ID token for {@code subject} and {@code email}. */
  public JWTClaimsSet.Builder claims(final String subject, final String email, final String nonce) {
    final var now = Instant.now();
    return new JWTClaimsSet.Builder()
        .issuer(this.issuer())
        .audience(List.of(CLIENT_ID))
        .subject(subject)
        .claim("email", email)
        .claim("email_verified", true)
        .claim("name", "Ada Lovelace")
        .claim("nonce", nonce)
        .issueTime(Date.from(now))
        .expirationTime(Date.from(now.plusSeconds(300)));
  }

  /** The ID token the next token request answers, signed with the published key. */
  public void nextIdToken(final JWTClaimsSet claims) {
    this.idToken = sign(this.key, claims);
  }

  /** The ID token the next token request answers, signed with a key the JWKS does not have. */
  public void nextIdTokenOfUnknownKey(final JWTClaimsSet claims) {
    this.idToken = sign(this.otherKey, claims);
  }

  /** Changes the claims of a good token for one case. */
  public void nextIdToken(
      final String subject,
      final String email,
      final String nonce,
      final UnaryOperator<JWTClaimsSet.Builder> change) {
    this.nextIdToken(change.apply(this.claims(subject, email, nonce)).build());
  }

  private static String sign(final RSAKey key, final JWTClaimsSet claims) {
    try {
      final var jwt =
          new SignedJWT(
              new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(), claims);
      jwt.sign(new RSASSASigner(key));
      return jwt.serialize();
    } catch (final JOSEException e) {
      throw new IllegalStateException(e);
    }
  }

  private void discovery(final HttpExchange exchange) throws IOException {
    final var issuer = this.issuer();
    answer(
        exchange,
        """
        {"issuer":"%1$s","authorization_endpoint":"%1$s/authorize","token_endpoint":"%1$s/token",
        "jwks_uri":"%1$s/jwks","response_types_supported":["code"],
        "subject_types_supported":["public"],"id_token_signing_alg_values_supported":["RS256"]}
        """
            .formatted(issuer));
  }

  private void token(final HttpExchange exchange) throws IOException {
    this.lastAuthorization = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"));
    exchange.getRequestBody().readAllBytes();
    answer(
        exchange,
        """
        {"access_token":"at-1","token_type":"Bearer","expires_in":300,"id_token":"%s"}
        """
            .formatted(this.idToken));
  }

  private static void answer(final HttpExchange exchange, final String body) throws IOException {
    final var bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(200, bytes.length);
    try (var out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }

  @Override
  public void close() {
    this.server.stop(0);
  }
}
