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
package io.repsy.libs.sso.saml;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.libs.sso.SsoFailure;
import io.repsy.libs.sso.SsoProtocolException;
import io.repsy.libs.sso.constants.SsoProtocolConstants;
import io.repsy.libs.sso.saml.TestSamlIdentityProvider.Options;
import java.io.ByteArrayInputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.Signature;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import net.shibboleth.shared.xml.ParserPool;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.opensaml.saml.saml2.core.NameIDType;
import org.opensaml.xmlsec.signature.support.SignatureConstants;

/** The SAML service provider: the request it sends and every check of the response it reads. */
class SamlServiceTest {

  private static final String SP = "https://repsy.example.test/api/auth/sso/saml/acme";
  private static final String ACS = SP + "/acs";
  private static final String REQUEST_ID = "_request-1";
  private static final String EMAIL = "Ada@Example.TEST";

  private static ParserPool parserPool;
  private static TestSamlIdentityProvider idp;
  private static SamlService service;
  private static SamlConnectionInfo connection;

  @BeforeAll
  static void createService() {
    parserPool = OpenSamlUtils.parserPool();
    idp = new TestSamlIdentityProvider();
    service =
        new SamlService(
            new SamlKeyService(
                SamlTestKeys.NEXT_KEY,
                SamlTestKeys.NEXT_CERTIFICATE,
                SamlTestKeys.OTHER_KEY,
                SamlTestKeys.OTHER_CERTIFICATE),
            parserPool);
    connection =
        new SamlConnectionInfo(
            SP,
            ACS,
            TestSamlIdentityProvider.ENTITY_ID,
            TestSamlIdentityProvider.SSO_URL,
            idp.certificatePem(),
            "Groups");
  }

  @Test
  @DisplayName("A good response gives the person, the assertion id and its expiry")
  void readsAGoodResponse() {
    final var notOnOrAfter = Instant.now().plusSeconds(300);

    final var result =
        read(
            o -> {
              o.assertionId = "_assertion-1";
              o.notOnOrAfter = notOnOrAfter;
            });

    assertThat(result.claims().subject()).isEqualTo("persistent-x");
    assertThat(result.claims().email()).isEqualTo("ada@example.test");
    assertThat(result.claims().name()).isEqualTo("Ada Lovelace");
    assertThat(result.claims().groups()).containsExactly("developers");
    assertThat(result.assertionId()).isEqualTo("_assertion-1");
    assertThat(result.expiresAt())
        .isEqualTo(
            notOnOrAfter.truncatedTo(ChronoUnit.MILLIS).plus(SsoProtocolConstants.CLOCK_SKEW));
  }

  @Test
  @DisplayName("A response signed on the response only, or on the assertion only, is taken")
  void oneSignatureIsEnough() {
    assertThat(read(o -> o.signAssertion = false).claims().email()).isEqualTo("ada@example.test");
    assertThat(read(o -> o.signResponse = false).claims().email()).isEqualTo("ada@example.test");
  }

  @Test
  @DisplayName("An address NameID is the address; a transient one makes the address the subject")
  void nameIdFormats() {
    final var byNameId =
        service.read(
            connection,
            idp.response(
                REQUEST_ID, ACS, SP, "Bob@Example.TEST", o -> o.nameIdFormat = NameIDType.EMAIL),
            REQUEST_ID::equals);
    final var transientId =
        read(
            o -> {
              o.nameIdFormat = NameIDType.TRANSIENT;
              o.groups = List.of();
            });

    assertThat(byNameId.claims().email()).isEqualTo("bob@example.test");
    assertThat(byNameId.claims().groups()).isEmpty();
    assertThat(transientId.claims().subject()).isEqualTo("ada@example.test");
  }

  @Test
  @DisplayName("Unsigned, wrongly signed, weakly signed, expired and misaddressed are refused")
  void badResponsesAreRefused() {
    final Map<String, Consumer<Options>> cases = new HashMap<>();
    cases.put(
        "unsigned",
        o -> {
          o.signResponse = false;
          o.signAssertion = false;
        });
    cases.put("other key", o -> o.signWithOtherKey = true);
    cases.put("SHA-1", o -> o.signatureAlgorithm = SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA1);
    cases.put("expired", o -> o.notOnOrAfter = Instant.now().minusSeconds(600));
    cases.put("not yet valid", o -> o.notBefore = Instant.now().plusSeconds(600));
    cases.put("no conditions", o -> o.withConditions = false);
    cases.put("audience", o -> o.audience = "https://other.example");
    cases.put("destination", o -> o.destination = "https://other.example/acs");
    cases.put("recipient", o -> o.recipient = "https://other.example/acs");
    cases.put("issuer", o -> o.issuer = "https://evil.example");

    cases.forEach(
        (name, change) ->
            assertThatThrownBy(() -> read(change))
                .as(name)
                .isInstanceOfSatisfying(
                    SsoProtocolException.class,
                    e -> assertThat(e.failure()).isEqualTo(SsoFailure.TOKEN_INVALID)));
  }

  @Test
  @DisplayName("A failed status is an IdP error, and a response without an address is refused")
  void statusAndAddress() {
    expect(
        () -> read(o -> o.status = "urn:oasis:names:tc:SAML:2.0:status:Requester"),
        SsoFailure.IDP_ERROR);
    expect(
        () ->
            service.read(
                connection,
                idp.response(REQUEST_ID, ACS, SP, "persistent-x", o -> o.email = null),
                REQUEST_ID::equals),
        SsoFailure.EMAIL_NOT_VERIFIED);
  }

  @Test
  @DisplayName("A response to no request of ours is refused as unsolicited")
  void unsolicitedResponseIsRefused() {
    final var response = idp.response("_unknown", ACS, SP, "nobody", o -> o.email = EMAIL);

    expect(() -> service.read(connection, response, REQUEST_ID::equals), SsoFailure.STATE_INVALID);
  }

  @Test
  @DisplayName("A second assertion wrapped around the signed one is refused")
  void signatureWrappingIsRefused() {
    final var signed = idp.responseXml(REQUEST_ID, ACS, SP, "victim", o -> o.email = EMAIL);
    final var assertionStart = signed.indexOf("<saml2:Assertion");
    final var evil =
        signed
            .substring(assertionStart, signed.indexOf("</saml2:Assertion>") + 18)
            .replace("victim", "attacker");
    final var doubled =
        signed.substring(0, assertionStart) + evil + signed.substring(assertionStart);

    expect(() -> readXml(doubled), SsoFailure.TOKEN_INVALID);
  }

  @Test
  @DisplayName("Two elements with the same ID are refused, whatever they are")
  void duplicateIdsAreRefused() {
    final var signed =
        idp.responseXml(
            REQUEST_ID,
            ACS,
            SP,
            "victim",
            o -> {
              o.email = EMAIL;
              o.assertionId = "_duplicate";
            });
    final var end = signed.lastIndexOf("</");
    final var withExtension =
        signed.substring(0, end)
            + "<x:Copy xmlns:x=\"urn:x\" ID=\"_duplicate\"/>"
            + signed.substring(end);

    expect(() -> readXml(withExtension), SsoFailure.TOKEN_INVALID);
  }

  @Test
  @DisplayName(
      "A DOCTYPE (XXE), garbage, a huge body and a document that is no Response are refused")
  void unparsableDocumentsAreRefused() {
    final var xxe =
        "<?xml version=\"1.0\"?><!DOCTYPE r [<!ENTITY x SYSTEM \"file:///etc/passwd\">]>"
            + "<samlp:Response xmlns:samlp=\"urn:oasis:names:tc:SAML:2.0:protocol\">&x;"
            + "</samlp:Response>";
    final var assertionOnly =
        "<saml2:Assertion xmlns:saml2=\"urn:oasis:names:tc:SAML:2.0:assertion\" ID=\"_a\"/>";
    final var encrypted =
        "<samlp:Response xmlns:samlp=\"urn:oasis:names:tc:SAML:2.0:protocol\""
            + " xmlns:saml2=\"urn:oasis:names:tc:SAML:2.0:assertion\"><saml2:Assertion ID=\"_a\"/>"
            + "<saml2:EncryptedAssertion/></samlp:Response>";

    expect(() -> readXml(xxe), SsoFailure.TOKEN_INVALID);
    expect(() -> readXml(assertionOnly), SsoFailure.TOKEN_INVALID);
    expect(() -> readXml(encrypted), SsoFailure.TOKEN_INVALID);
    expect(() -> readXml("not xml"), SsoFailure.TOKEN_INVALID);
    expect(
        () -> service.read(connection, "%%% not base64 %%%", REQUEST_ID::equals),
        SsoFailure.TOKEN_INVALID);
    expect(
        () ->
            service.read(
                connection,
                "A".repeat(SsoProtocolConstants.MAX_SAML_RESPONSE_CHARS + 1),
                REQUEST_ID::equals),
        SsoFailure.TOKEN_INVALID);
  }

  @Test
  @DisplayName("The AuthnRequest is deflated, addressed to the IdP and signed with the SP key")
  void authnRequestIsSigned() throws Exception {
    final var uri = service.authnRequest(connection, REQUEST_ID, "state-1");
    final var query = uri.getRawQuery();
    final var signed = query.substring(0, query.indexOf("&Signature="));
    final var signature =
        Base64.getDecoder()
            .decode(
                URLDecoder.decode(
                    query.substring(query.indexOf("&Signature=") + 11), StandardCharsets.UTF_8));
    final var verifier = Signature.getInstance("SHA256withRSA");
    verifier.initVerify(SamlCertificateUtils.parse(SamlTestKeys.NEXT_CERTIFICATE).getFirst());
    verifier.update(signed.getBytes(StandardCharsets.UTF_8));

    assertThat(uri.toString()).startsWith(TestSamlIdentityProvider.SSO_URL + "?SAMLRequest=");
    assertThat(verifier.verify(signature)).isTrue();
    assertThat(TestSamlIdentityProvider.requestId(param(query, "SAMLRequest")))
        .isEqualTo(REQUEST_ID);
    assertThat(inflate(param(query, "SAMLRequest")))
        .contains("AssertionConsumerServiceURL=\"" + ACS + "\"")
        .contains("Destination=\"" + TestSamlIdentityProvider.SSO_URL + "\"")
        .contains(SP);
    assertThat(param(query, "RelayState")).isEqualTo("state-1");
  }

  @Test
  @DisplayName("An IdP URL with a query gets the request appended to it")
  void authnRequestKeepsTheIdpQuery() {
    final var withQuery =
        new SamlConnectionInfo(
            SP, ACS, "urn:idp", "https://idp.example.test/sso?tenant=1", "", null);

    assertThat(service.authnRequest(withQuery, REQUEST_ID, "s").toString())
        .startsWith("https://idp.example.test/sso?tenant=1&SAMLRequest=");
  }

  @Test
  @DisplayName("The SP metadata names the entity id, the ACS and both certificates, escaped")
  void spMetadata() {
    final var quoted =
        new SamlConnectionInfo(SP + "?a=1&b=\"2\"", ACS, "urn:idp", "https://i/sso", "", null);

    final var metadata = service.metadata(quoted);

    assertThat(metadata)
        .contains("entityID=\"" + SP + "?a=1&amp;b=&quot;2&quot;\"")
        .contains("Location=\"" + ACS + "\"")
        .contains("AuthnRequestsSigned=\"true\"");
    assertThat(metadata.split("<ds:X509Certificate>")).hasSize(3);
    assertThat(SamlService.escape("<'>")).isEqualTo("&lt;&#39;&gt;");
  }

  @Test
  @DisplayName("Request ids are fresh NCNames, and SAML is on only with a key")
  void requestIdsAndConfiguration() {
    final var id = SamlService.newRequestId();

    assertThat(id).startsWith("_").hasSize(1 + 2 * SsoProtocolConstants.SAML_REQUEST_ID_BYTES);
    assertThat(SamlService.newRequestId()).isNotEqualTo(id);
    assertThat(service.isConfigured()).isTrue();
    assertThat(
            new SamlService(new SamlKeyService(null, null, null, null), parserPool).isConfigured())
        .isFalse();
  }

  private static SamlResult read(final Consumer<Options> change) {
    return service.read(
        connection,
        idp.response(
            REQUEST_ID,
            ACS,
            SP,
            "persistent-x",
            o -> {
              o.email = EMAIL;
              change.accept(o);
            }),
        REQUEST_ID::equals);
  }

  private static SamlResult readXml(final String xml) {
    return service.read(
        connection,
        Base64.getEncoder().encodeToString(xml.getBytes(StandardCharsets.UTF_8)),
        REQUEST_ID::equals);
  }

  private static String param(final String query, final String name) {
    for (final var pair : query.split("&")) {
      if (pair.startsWith(name + "=")) {
        return URLDecoder.decode(pair.substring(name.length() + 1), StandardCharsets.UTF_8);
      }
    }
    throw new IllegalArgumentException(name);
  }

  private static String inflate(final String samlRequest) throws java.io.IOException {
    try (var in =
        new InflaterInputStream(
            new ByteArrayInputStream(Base64.getDecoder().decode(samlRequest)),
            new Inflater(true))) {
      return new String(in.readAllBytes(), StandardCharsets.UTF_8);
    }
  }

  private static void expect(final ThrowingCallable call, final SsoFailure failure) {
    assertThatThrownBy(call)
        .isInstanceOfSatisfying(
            SsoProtocolException.class, e -> assertThat(e.failure()).isEqualTo(failure));
  }
}
