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

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.JWKSourceBuilder;
import com.nimbusds.jose.proc.BadJOSEException;
import com.nimbusds.jose.proc.JWSVerificationKeySelector;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jose.util.Resource;
import com.nimbusds.jose.util.ResourceRetriever;
import com.nimbusds.jwt.JWT;
import com.nimbusds.oauth2.sdk.AuthorizationCode;
import com.nimbusds.oauth2.sdk.AuthorizationCodeGrant;
import com.nimbusds.oauth2.sdk.ParseException;
import com.nimbusds.oauth2.sdk.ResponseType;
import com.nimbusds.oauth2.sdk.Scope;
import com.nimbusds.oauth2.sdk.TokenRequest;
import com.nimbusds.oauth2.sdk.auth.ClientAuthentication;
import com.nimbusds.oauth2.sdk.auth.ClientAuthenticationMethod;
import com.nimbusds.oauth2.sdk.auth.ClientSecretBasic;
import com.nimbusds.oauth2.sdk.auth.ClientSecretPost;
import com.nimbusds.oauth2.sdk.auth.Secret;
import com.nimbusds.oauth2.sdk.http.HTTPRequest;
import com.nimbusds.oauth2.sdk.http.HTTPResponse;
import com.nimbusds.oauth2.sdk.id.ClientID;
import com.nimbusds.oauth2.sdk.id.Issuer;
import com.nimbusds.oauth2.sdk.id.State;
import com.nimbusds.oauth2.sdk.pkce.CodeChallengeMethod;
import com.nimbusds.oauth2.sdk.pkce.CodeVerifier;
import com.nimbusds.openid.connect.sdk.AuthenticationRequest;
import com.nimbusds.openid.connect.sdk.Nonce;
import com.nimbusds.openid.connect.sdk.OIDCTokenResponse;
import com.nimbusds.openid.connect.sdk.OIDCTokenResponseParser;
import com.nimbusds.openid.connect.sdk.claims.IDTokenClaimsSet;
import com.nimbusds.openid.connect.sdk.op.OIDCProviderMetadata;
import com.nimbusds.openid.connect.sdk.validators.IDTokenValidator;
import io.repsy.libs.sso.SsoClaims;
import io.repsy.libs.sso.SsoFailure;
import io.repsy.libs.sso.SsoProtocolException;
import io.repsy.libs.sso.constants.SsoProtocolConstants;
import io.repsy.libs.sso.http.SsoHttpClient;
import io.repsy.libs.sso.http.SsoUrlUtils;
import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/**
 * The OIDC relying party, with Nimbus: the IdP's discovery document, the authorization request
 * (state, nonce, PKCE S256), the code exchange (client secret basic or post) and the ID token
 * checks.
 *
 * <p>Every call to the IdP goes through the product's {@link SsoHttpClient}, to an https URL (or
 * http to an allow-listed host), with at most {@link SsoProtocolConstants#MAX_IDP_RESPONSE_BYTES}
 * read. The discovery document is kept {@link SsoProtocolConstants#DISCOVERY_TTL}; the keys of the
 * JWKS are cached by Nimbus, which fetches them again when a token names a key id it does not know.
 */
public class OidcService {

  private static final int MAX_CACHED_ISSUERS = 1000;
  private static final Set<JWSAlgorithm> DEFAULT_ALGORITHMS = Set.of(JWSAlgorithm.RS256);
  private static final String DISCOVERY_PATH = "/.well-known/openid-configuration";
  private static final String JSON = "application/json";

  private final SsoHttpClient http;
  private final Set<String> httpHosts;
  private final ResourceRetriever retriever = this::retrieve;
  private final Cache<String, OIDCProviderMetadata> discovery =
      CacheBuilder.newBuilder()
          .maximumSize(MAX_CACHED_ISSUERS)
          .expireAfterWrite(SsoProtocolConstants.DISCOVERY_TTL)
          .build();
  private final Cache<URI, JWKSource<SecurityContext>> keySources =
      CacheBuilder.newBuilder()
          .maximumSize(MAX_CACHED_ISSUERS)
          .expireAfterAccess(SsoProtocolConstants.DISCOVERY_TTL)
          .build();

  /**
   * @param http the product's client to the IdPs
   * @param httpHosts the hosts that may be called over plain http (a test harness)
   */
  public OidcService(final SsoHttpClient http, final Set<String> httpHosts) {
    this.http = http;
    this.httpHosts = SsoUrlUtils.normalize(httpHosts);
  }

  /** The IdP's discovery document, whose issuer must be {@code issuer}. */
  public OIDCProviderMetadata discover(final String issuer) {
    try {
      return this.discovery.get(issuer, () -> this.fetchMetadata(issuer));
    } catch (final ExecutionException | RuntimeException e) {
      final var cause = e.getCause() instanceof SsoProtocolException refused ? refused : null;
      throw cause != null ? cause : idpError("discovery failed: " + e.getClass().getSimpleName());
    }
  }

  /** The URL that sends the browser to the IdP. */
  public URI authorizationUri(
      final OIDCProviderMetadata metadata,
      final OidcConnectionInfo connection,
      final URI redirectUri,
      final String state,
      final String nonce,
      final CodeVerifier verifier) {

    return new AuthenticationRequest.Builder(
            ResponseType.CODE,
            scope(connection.scopes()),
            new ClientID(connection.clientId()),
            redirectUri)
        .endpointURI(metadata.getAuthorizationEndpointURI())
        .state(new State(state))
        .nonce(new Nonce(nonce))
        .codeChallenge(verifier, CodeChallengeMethod.S256)
        .build()
        .toURI();
  }

  /**
   * Exchanges the code and checks the ID token: its signature from the IdP's keys, {@code iss},
   * {@code aud}, {@code azp}, {@code exp} and {@code iat} with {@link
   * SsoProtocolConstants#CLOCK_SKEW}, and that {@code isExpectedNonce} accepts its {@code nonce}.
   */
  public SsoClaims signIn(
      final OIDCProviderMetadata metadata,
      final OidcConnectionInfo connection,
      final URI redirectUri,
      final String code,
      final CodeVerifier verifier,
      final Predicate<String> isExpectedNonce) {

    final var idToken = this.exchange(metadata, connection, redirectUri, code, verifier);
    final var claims = this.validate(metadata, connection, idToken);
    final var nonce = claims.getNonce();

    if (nonce == null || !isExpectedNonce.test(nonce.getValue())) {
      throw new SsoProtocolException(SsoFailure.TOKEN_INVALID, "nonce");
    }

    return OidcClaimsUtils.toClaims(claims, connection.groupsClaim());
  }

  /** An IdP URL: https, or http to an allow-listed host. */
  URI checked(final @Nullable URI uri) {
    if (uri == null || uri.getHost() == null) {
      throw idpError("the IdP named no usable URL");
    }

    if (!SsoUrlUtils.isIdpUrl(uri, this.httpHosts)) {
      throw idpError("the IdP URL is not https");
    }

    return uri;
  }

  private OIDCProviderMetadata fetchMetadata(final String issuer) throws IOException {
    final var base = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
    final var metadata = parseMetadata(this.get(this.checked(URI.create(base + DISCOVERY_PATH))));

    if (!issuer.equals(metadata.getIssuer().getValue())) {
      throw idpError("the discovery document names another issuer");
    }

    return metadata;
  }

  private static OIDCProviderMetadata parseMetadata(final String body) {
    try {
      return OIDCProviderMetadata.parse(body);
    } catch (final ParseException e) {
      throw idpError("the discovery document is not valid: " + e.getMessage());
    }
  }

  private JWT exchange(
      final OIDCProviderMetadata metadata,
      final OidcConnectionInfo connection,
      final URI redirectUri,
      final String code,
      final CodeVerifier verifier) {

    final var request =
        new TokenRequest(
            this.checked(metadata.getTokenEndpointURI()),
            clientAuthentication(metadata, connection),
            new AuthorizationCodeGrant(new AuthorizationCode(code), redirectUri, verifier));

    try {
      final var response = OIDCTokenResponseParser.parse(this.send(request.toHTTPRequest()));

      if (!response.indicatesSuccess()) {
        final var error = response.toErrorResponse().getErrorObject();
        throw idpError("token endpoint answered " + error.getCode());
      }

      return ((OIDCTokenResponse) response.toSuccessResponse()).getOIDCTokens().getIDToken();
    } catch (final IOException | ParseException | ClassCastException e) {
      throw idpError("token exchange failed: " + e.getClass().getSimpleName());
    }
  }

  private IDTokenClaimsSet validate(
      final OIDCProviderMetadata metadata, final OidcConnectionInfo connection, final JWT idToken) {

    final var validator =
        new IDTokenValidator(
            new Issuer(metadata.getIssuer().getValue()),
            new ClientID(connection.clientId()),
            new JWSVerificationKeySelector<>(
                algorithms(metadata), this.keySource(metadata.getJWKSetURI())),
            null);
    validator.setMaxClockSkew((int) SsoProtocolConstants.CLOCK_SKEW.toSeconds());

    try {
      return validator.validate(idToken, null);
    } catch (final BadJOSEException | JOSEException e) {
      throw new SsoProtocolException(
          SsoFailure.TOKEN_INVALID, Objects.requireNonNullElse(e.getMessage(), "token"));
    }
  }

  private JWKSource<SecurityContext> keySource(final @Nullable URI jwksUri) {
    final var checked = this.checked(jwksUri);

    try {
      return this.keySources.get(
          checked, () -> JWKSourceBuilder.create(checked.toURL(), this.retriever).build());
    } catch (final ExecutionException e) {
      throw idpError("the JWKS URL is not usable");
    }
  }

  private static Set<JWSAlgorithm> algorithms(final OIDCProviderMetadata metadata) {
    final var advertised = metadata.getIDTokenJWSAlgs();

    if (advertised == null) {
      return DEFAULT_ALGORITHMS;
    }

    final var asymmetric = new HashSet<JWSAlgorithm>();

    for (final var algorithm : advertised) {
      if (JWSAlgorithm.Family.SIGNATURE.contains(algorithm)) {
        asymmetric.add(algorithm);
      }
    }

    return asymmetric.isEmpty() ? DEFAULT_ALGORITHMS : asymmetric;
  }

  private static ClientAuthentication clientAuthentication(
      final OIDCProviderMetadata metadata, final OidcConnectionInfo connection) {

    final var clientId = new ClientID(connection.clientId());
    final var secret = new Secret(connection.clientSecret());
    final var methods = metadata.getTokenEndpointAuthMethods();

    if (methods == null || methods.contains(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)) {
      return new ClientSecretBasic(clientId, secret);
    }

    return new ClientSecretPost(clientId, secret);
  }

  private static Scope scope(final @Nullable String extra) {
    final var scope = Scope.parse(SsoProtocolConstants.BASE_SCOPES);

    if (extra != null && !extra.isBlank()) {
      scope.addAll(Objects.requireNonNull(Scope.parse(extra)));
    }

    return scope;
  }

  private Resource retrieve(final URL url) throws IOException {
    try {
      return new Resource(this.get(this.checked(url.toURI())), JSON);
    } catch (final URISyntaxException | SsoProtocolException e) {
      throw new IOException("the JWKS could not be fetched", e);
    }
  }

  private String get(final URI uri) throws IOException {
    return this.http.get(uri, JSON, SsoProtocolConstants.MAX_IDP_RESPONSE_BYTES);
  }

  private HTTPResponse send(final HTTPRequest request) throws IOException {
    final var answer =
        this.http.post(
            request.getURI(),
            request.getHeaderMap(),
            Objects.requireNonNullElse(request.getBody(), ""),
            SsoProtocolConstants.MAX_IDP_RESPONSE_BYTES);
    final var response = new HTTPResponse(answer.status());

    try {
      if (answer.contentType() != null) {
        response.setContentType(answer.contentType());
      }
    } catch (final ParseException e) {
      throw new IOException("the token endpoint sent an unusable content type", e);
    }

    response.setBody(answer.body());

    return response;
  }

  private static SsoProtocolException idpError(final String reason) {
    return new SsoProtocolException(SsoFailure.IDP_ERROR, reason);
  }
}
