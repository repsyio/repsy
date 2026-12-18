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
package io.repsy.libs.sso.oidc;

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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * An OIDC identity provider for the tests, on 127.0.0.1: its discovery document, its JWKS and a
 * token endpoint that answers the ID token the test set with {@link #nextIdToken}.
 */
final class TestOidcIdentityProvider implements AutoCloseable {

  static final String CLIENT_ID = "repsy";

  /** RSA keys are slow to make, so every IdP of a run starts with the same two. */
  private static final RSAKey FIRST_KEY = generate("k1");

  private static final RSAKey UNKNOWN_KEY = generate("unknown");

  private final HttpServer server;
  private final RSAKey otherKey;
  private volatile RSAKey key;
  private volatile String idToken = "";
  private volatile String lastAuthorization = "";
  private volatile String lastTokenBody = "";
  private volatile String authMethods = "[\"client_secret_basic\",\"client_secret_post\"]";
  private volatile String signingAlgorithms = "[\"RS256\"]";
  private volatile String discoveryIssuer = "";
  private volatile String tokenAnswer = "";
  private volatile int tokenStatus = 200;
  private final AtomicInteger discoveryCalls = new AtomicInteger();

  TestOidcIdentityProvider() {
    try {
      this.key = FIRST_KEY;
      this.otherKey = UNKNOWN_KEY;
      this.server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    } catch (final IOException e) {
      throw new UncheckedIOException(e);
    }

    this.server.createContext("/.well-known/openid-configuration", this::discovery);
    this.server.createContext(
        "/jwks", exchange -> answer(exchange, 200, new JWKSet(this.key.toPublicJWK()).toString()));
    this.server.createContext("/token", this::token);
    this.server.start();
  }

  String issuer() {
    return "http://127.0.0.1:" + this.server.getAddress().getPort();
  }

  OidcConnectionInfo connection(final String groupsClaim) {
    return new OidcConnectionInfo(this.issuer(), CLIENT_ID, "secret-1", "groups", groupsClaim);
  }

  String lastAuthorization() {
    return this.lastAuthorization;
  }

  String lastTokenBody() {
    return this.lastTokenBody;
  }

  int discoveryCalls() {
    return this.discoveryCalls.get();
  }

  /** The token endpoint authentication methods the discovery document advertises (JSON array). */
  void authMethods(final String methods) {
    this.authMethods = methods;
  }

  /** The ID token signing algorithms the discovery document advertises (JSON array). */
  void signingAlgorithms(final String algorithms) {
    this.signingAlgorithms = algorithms;
  }

  /** The issuer the discovery document names, when it is not this IdP's own. */
  void discoveryIssuer(final String issuer) {
    this.discoveryIssuer = issuer;
  }

  /** What the token endpoint answers in place of the ID token. */
  void tokenAnswer(final int status, final String body) {
    this.tokenStatus = status;
    this.tokenAnswer = body;
  }

  /** A new signing key with a new key id, the only one the JWKS publishes from now on. */
  void rotateKey(final String keyId) {
    this.key = generate(keyId);
  }

  /** The claims of a good ID token for {@code subject} and {@code email}. */
  JWTClaimsSet.Builder claims(final String subject, final String email, final String nonce) {
    final var now = Instant.now();
    return new JWTClaimsSet.Builder()
        .issuer(this.issuer())
        .audience(List.of(CLIENT_ID))
        .subject(subject)
        .claim("email", email)
        .claim("email_verified", true)
        .claim("name", "Ada Lovelace")
        .claim("groups", List.of("dev", "ops"))
        .claim("nonce", nonce)
        .issueTime(Date.from(now))
        .expirationTime(Date.from(now.plusSeconds(300)));
  }

  /** The ID token the next token request answers, signed with the published key. */
  void nextIdToken(final JWTClaimsSet claims) {
    this.idToken = sign(this.key, claims);
  }

  /** The ID token the next token request answers, signed with a key the JWKS does not have. */
  void nextIdTokenOfUnknownKey(final JWTClaimsSet claims) {
    this.idToken = sign(this.otherKey, claims);
  }

  private static RSAKey generate(final String keyId) {
    try {
      return new RSAKeyGenerator(2048).keyID(keyId).generate();
    } catch (final JOSEException e) {
      throw new IllegalStateException(e);
    }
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
    this.discoveryCalls.incrementAndGet();
    final var issuer = this.issuer();
    final var named = this.discoveryIssuer.isEmpty() ? issuer : this.discoveryIssuer;
    answer(
        exchange,
        200,
        """
        {"issuer":"%2$s","authorization_endpoint":"%1$s/authorize","token_endpoint":"%1$s/token",
        "jwks_uri":"%1$s/jwks","response_types_supported":["code"],
        "subject_types_supported":["public"],"id_token_signing_alg_values_supported":%3$s,
        "token_endpoint_auth_methods_supported":%4$s}
        """
            .formatted(issuer, named, this.signingAlgorithms, this.authMethods));
  }

  private void token(final HttpExchange exchange) throws IOException {
    this.lastAuthorization = String.valueOf(exchange.getRequestHeaders().getFirst("Authorization"));
    this.lastTokenBody =
        new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

    if (!this.tokenAnswer.isEmpty()) {
      answer(exchange, this.tokenStatus, this.tokenAnswer);
      return;
    }

    answer(
        exchange,
        200,
        """
        {"access_token":"at-1","token_type":"Bearer","expires_in":300,"id_token":"%s"}
        """
            .formatted(this.idToken));
  }

  private static void answer(final HttpExchange exchange, final int status, final String body)
      throws IOException {
    final var bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().add("Content-Type", "application/json");
    exchange.sendResponseHeaders(status, bytes.length);
    try (var out = exchange.getResponseBody()) {
      out.write(bytes);
    }
  }

  @Override
  public void close() {
    this.server.stop(0);
  }
}
