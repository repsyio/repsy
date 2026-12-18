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

import io.repsy.libs.sso.SsoClaims;
import io.repsy.libs.sso.SsoFailure;
import io.repsy.libs.sso.SsoProtocolException;
import io.repsy.libs.sso.constants.SsoProtocolConstants;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.CertificateEncodingException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Stream;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import javax.xml.namespace.QName;
import net.shibboleth.shared.xml.ParserPool;
import net.shibboleth.shared.xml.SerializeSupport;
import net.shibboleth.shared.xml.XMLParserException;
import org.jspecify.annotations.Nullable;
import org.opensaml.core.xml.XMLObject;
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport;
import org.opensaml.core.xml.io.MarshallingException;
import org.opensaml.core.xml.io.UnmarshallingException;
import org.opensaml.saml.common.SAMLVersion;
import org.opensaml.saml.common.xml.SAMLConstants;
import org.opensaml.saml.saml2.core.Assertion;
import org.opensaml.saml.saml2.core.Attribute;
import org.opensaml.saml.saml2.core.AuthnRequest;
import org.opensaml.saml.saml2.core.Issuer;
import org.opensaml.saml.saml2.core.NameID;
import org.opensaml.saml.saml2.core.NameIDPolicy;
import org.opensaml.saml.saml2.core.NameIDType;
import org.opensaml.saml.saml2.core.Response;
import org.opensaml.saml.saml2.core.StatusCode;
import org.opensaml.saml.saml2.core.SubjectConfirmation;
import org.opensaml.saml.security.impl.SAMLSignatureProfileValidator;
import org.opensaml.security.x509.BasicX509Credential;
import org.opensaml.xmlsec.signature.support.SignatureConstants;
import org.opensaml.xmlsec.signature.support.SignatureException;
import org.opensaml.xmlsec.signature.support.SignatureValidator;
import org.w3c.dom.Document;
import org.w3c.dom.Element;

/**
 * The SAML 2.0 service provider, with OpenSAML: the SP metadata, the signed {@code AuthnRequest}
 * (HTTP-Redirect) and the checks of the IdP's response at the assertion consumer service
 * (HTTP-POST).
 *
 * <p>A response is accepted only when every one of these holds; any other is refused with {@link
 * SsoFailure#TOKEN_INVALID} ({@link SsoFailure#STATE_INVALID} for an answer to no request of ours,
 * {@link SsoFailure#IDP_ERROR} for a status other than Success):
 *
 * <ul>
 *   <li>the document parses without a DOCTYPE, has one {@code Response} and one {@code Assertion},
 *       no encrypted assertion and no two elements with the same {@code ID}, so a signature cannot
 *       vouch for one element while another is read (signature wrapping);
 *   <li>the response, the assertion or both are signed, by RSA or ECDSA with SHA-256 or stronger,
 *       with a certificate of the connection; each signature covers the element that holds it;
 *   <li>status Success, {@code Destination} the ACS URL, {@code InResponseTo} the request this
 *       sign-in started (no IdP-initiated sign-in), issuers the connection's IdP;
 *   <li>{@code Conditions} with our entity id as audience and a validity that includes now, a
 *       bearer {@code SubjectConfirmation} for the ACS URL that has not expired; two minutes of
 *       skew.
 * </ul>
 */
public class SamlService {

  private static final String PROTOCOL_NS = SAMLConstants.SAML20P_NS;
  private static final String ASSERTION_NS = SAMLConstants.SAML20_NS;
  private static final String BEARER = "urn:oasis:names:tc:SAML:2.0:cm:bearer";
  private static final Set<String> SIGNATURE_ALGORITHMS =
      Set.of(
          SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA256,
          SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA384,
          SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA512,
          SignatureConstants.ALGO_ID_SIGNATURE_ECDSA_SHA256,
          SignatureConstants.ALGO_ID_SIGNATURE_ECDSA_SHA384,
          SignatureConstants.ALGO_ID_SIGNATURE_ECDSA_SHA512);

  /** Attribute names that carry the address, by the common IdPs (lower case). */
  private static final Set<String> EMAIL_ATTRIBUTES =
      Set.of(
          "email",
          "mail",
          "emailaddress",
          "urn:oid:0.9.2342.19200300.100.1.3",
          "http://schemas.xmlsoap.org/ws/2005/05/identity/claims/emailaddress");

  /** Attribute names that carry the display name (lower case). */
  private static final Set<String> NAME_ATTRIBUTES =
      Set.of(
          "displayname",
          "name",
          "cn",
          "urn:oid:2.16.840.1.113730.3.1.241",
          "http://schemas.microsoft.com/identity/claims/displayname");

  private static final SecureRandom RANDOM = new SecureRandom();

  private final SamlKeyService keys;
  private final ParserPool parserPool;
  private final Clock clock;

  /**
   * @param keys the SP key
   * @param parserPool the secure parser of {@link OpenSamlUtils#parserPool()}
   * @param clock the clock the validity of a response is judged by
   */
  public SamlService(final SamlKeyService keys, final ParserPool parserPool, final Clock clock) {
    this.keys = keys;
    this.parserPool = parserPool;
    this.clock = clock;
  }

  public SamlService(final SamlKeyService keys, final ParserPool parserPool) {
    this(keys, parserPool, Clock.systemUTC());
  }

  /** Whether SAML is on: Repsy has its SP key. */
  public boolean isConfigured() {
    return this.keys.isConfigured();
  }

  /** A fresh id for an {@code AuthnRequest}: an NCName, as SAML requires. */
  public static String newRequestId() {
    final var bytes = new byte[SsoProtocolConstants.SAML_REQUEST_ID_BYTES];
    RANDOM.nextBytes(bytes);
    return "_" + HexFormat.of().formatHex(bytes);
  }

  /** The SP metadata of the connection, for the IdP's administrator. */
  public String metadata(final SamlConnectionInfo connection) {

    final var keyDescriptors = new StringBuilder();

    for (final var certificate : this.keys.certificates()) {
      try {
        keyDescriptors
            .append("    <md:KeyDescriptor use=\"signing\"><ds:KeyInfo><ds:X509Data>")
            .append("<ds:X509Certificate>")
            .append(Base64.getEncoder().encodeToString(certificate.getEncoded()))
            .append("</ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor>\n");
      } catch (final CertificateEncodingException e) {
        throw new IllegalStateException("The SAML SP certificate cannot be encoded", e);
      }
    }

    return """
        <?xml version="1.0" encoding="UTF-8"?>
        <md:EntityDescriptor xmlns:md="urn:oasis:names:tc:SAML:2.0:metadata" \
        xmlns:ds="http://www.w3.org/2000/09/xmldsig#" entityID="%s">
          <md:SPSSODescriptor AuthnRequestsSigned="true" WantAssertionsSigned="true" \
        protocolSupportEnumeration="urn:oasis:names:tc:SAML:2.0:protocol">
        %s    <md:NameIDFormat>%s</md:NameIDFormat>
            <md:NameIDFormat>%s</md:NameIDFormat>
            <md:AssertionConsumerService Binding="%s" Location="%s" index="0" isDefault="true"/>
          </md:SPSSODescriptor>
        </md:EntityDescriptor>
        """
        .formatted(
            escape(connection.spEntityId()),
            keyDescriptors,
            NameIDType.PERSISTENT,
            NameIDType.EMAIL,
            SAMLConstants.SAML2_POST_BINDING_URI,
            escape(connection.acsUrl()));
  }

  /**
   * The IdP URL the browser goes to: a signed {@code AuthnRequest} with HTTP-Redirect binding
   * (deflated, base64, the query signed with the SP key by RSA-SHA256).
   */
  public URI authnRequest(
      final SamlConnectionInfo connection, final String requestId, final String relayState) {

    final AuthnRequest request = build(AuthnRequest.DEFAULT_ELEMENT_NAME, AuthnRequest.class);
    final var ssoUrl = connection.idpSsoUrl();
    request.setID(requestId);
    request.setVersion(SAMLVersion.VERSION_20);
    request.setIssueInstant(this.clock.instant());
    request.setDestination(ssoUrl);
    request.setAssertionConsumerServiceURL(connection.acsUrl());
    request.setProtocolBinding(SAMLConstants.SAML2_POST_BINDING_URI);

    final Issuer issuer = build(Issuer.DEFAULT_ELEMENT_NAME, Issuer.class);
    issuer.setValue(connection.spEntityId());
    request.setIssuer(issuer);

    final NameIDPolicy policy = build(NameIDPolicy.DEFAULT_ELEMENT_NAME, NameIDPolicy.class);
    policy.setAllowCreate(true);
    request.setNameIDPolicy(policy);

    final var query =
        "SAMLRequest="
            + encode(Base64.getEncoder().encodeToString(deflate(marshal(request))))
            + "&RelayState="
            + encode(relayState)
            + "&SigAlg="
            + encode(SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA256);

    return URI.create(
        ssoUrl
            + (ssoUrl.contains("?") ? "&" : "?")
            + query
            + "&Signature="
            + encode(this.sign(query)));
  }

  /**
   * Checks the IdP's {@code SAMLResponse} (base64, HTTP-POST) against the connection and the
   * request this sign-in started: {@code isOurRequest} accepts its id ({@code InResponseTo}).
   */
  public SamlResult read(
      final SamlConnectionInfo connection,
      final String encodedResponse,
      final Predicate<String> isOurRequest) {

    final var response = unmarshal(this.parse(encodedResponse).getDocumentElement());

    checkStatus(response);
    final var inResponseTo = checkInResponseTo(response, isOurRequest);

    if (!connection.acsUrl().equals(response.getDestination())) {
      throw refused("wrong Destination");
    }

    final var idp = connection.idpEntityId();
    checkIssuer(response.getIssuer(), idp, true);

    final var assertion = assertionOf(response);
    this.checkSignatures(connection, response, assertion);
    checkIssuer(assertion.getIssuer(), idp, false);

    final var now = this.clock.instant();
    final var expiresAt = this.checkConditions(connection, assertion, now);
    final var confirmedUntil = this.checkSubject(connection, assertion, inResponseTo, now);
    final var latest = expiresAt.isAfter(confirmedUntil) ? expiresAt : confirmedUntil;

    return new SamlResult(
        claims(connection, assertion),
        Objects.requireNonNull(assertion.getID()),
        latest.plus(SsoProtocolConstants.CLOCK_SKEW));
  }

  private static void checkStatus(final Response response) {

    final var status = response.getStatus();
    final var code = status == null ? null : status.getStatusCode();

    if (code == null || !StatusCode.SUCCESS.equals(code.getValue())) {
      throw new SsoProtocolException(SsoFailure.IDP_ERROR, "the IdP answered no Success");
    }
  }

  private static String checkInResponseTo(
      final Response response, final Predicate<String> isOurRequest) {

    final var inResponseTo = response.getInResponseTo();

    if (inResponseTo == null || !isOurRequest.test(inResponseTo)) {
      throw new SsoProtocolException(SsoFailure.STATE_INVALID, "unsolicited response");
    }

    return inResponseTo;
  }

  private static Assertion assertionOf(final Response response) {

    if (response.getAssertions().size() != 1) {
      throw refused("not one assertion");
    }

    final var assertion = response.getAssertions().getFirst();

    if (assertion.getID() == null || assertion.getID().isBlank()) {
      throw refused("assertion without ID");
    }

    return assertion;
  }

  private Document parse(final String encodedResponse) {

    final Document document;

    try {
      document = this.parserPool.parse(new ByteArrayInputStream(decode(encodedResponse)));
    } catch (final XMLParserException _) {
      throw refused("response not parsable");
    }

    checkShape(document);

    return document;
  }

  private static byte[] decode(final String encodedResponse) {

    if (encodedResponse.length() > SsoProtocolConstants.MAX_SAML_RESPONSE_CHARS) {
      throw refused("response too large");
    }

    try {
      return Base64.getMimeDecoder().decode(encodedResponse);
    } catch (final IllegalArgumentException _) {
      throw refused("response not base64");
    }
  }

  /**
   * One plain assertion in one response, and no two elements with the same id: a signature then
   * cannot vouch for one element while another is read (signature wrapping).
   */
  private static void checkShape(final Document document) {

    final var root = document.getDocumentElement();
    final var response =
        PROTOCOL_NS.equals(root.getNamespaceURI()) && "Response".equals(root.getLocalName());

    if (!response || !isPlain(document) || hasDuplicateIds(document)) {
      throw refused("not one plain assertion in one response, or a duplicate ID");
    }
  }

  private static boolean isPlain(final Document document) {
    return count(document, PROTOCOL_NS, "Response") == 1
        && count(document, ASSERTION_NS, "Assertion") == 1
        && count(document, ASSERTION_NS, "EncryptedAssertion") == 0;
  }

  private static void checkSignatures(
      final SamlConnectionInfo connection, final Response response, final Assertion assertion) {

    final var credentials =
        SamlCertificateUtils.parse(connection.idpCertificates()).stream()
            .map(BasicX509Credential::new)
            .toList();

    var signed = false;

    for (final var signature :
        new org.opensaml.xmlsec.signature.Signature[] {
          response.getSignature(), assertion.getSignature()
        }) {
      if (signature != null) {
        verify(signature, credentials);
        signed = true;
      }
    }

    if (!signed) {
      throw refused("unsigned");
    }
  }

  private static void verify(
      final org.opensaml.xmlsec.signature.Signature signature,
      final List<BasicX509Credential> credentials) {

    if (!SIGNATURE_ALGORITHMS.contains(signature.getSignatureAlgorithm())) {
      throw refused("signature algorithm " + signature.getSignatureAlgorithm());
    }

    try {
      new SAMLSignatureProfileValidator().validate(signature);
    } catch (final SignatureException _) {
      throw refused("signature profile");
    }

    for (final var credential : credentials) {
      try {
        SignatureValidator.validate(signature, credential);
        return;
      } catch (final SignatureException _) {
        // Try the next certificate: two may be active during an IdP key rollover.
      }
    }

    throw refused("signature");
  }

  private static Instant checkConditions(
      final SamlConnectionInfo connection, final Assertion assertion, final Instant now) {

    final var conditions = assertion.getConditions();
    final var notOnOrAfter = conditions == null ? null : conditions.getNotOnOrAfter();

    if (conditions == null || notOnOrAfter == null) {
      throw refused("no Conditions");
    }

    checkValidity(conditions.getNotBefore(), notOnOrAfter, now);

    final var entityId = connection.spEntityId();
    final var audiences = conditions.getAudienceRestrictions();
    final var forUs =
        !audiences.isEmpty()
            && audiences.stream()
                .allMatch(
                    restriction ->
                        restriction.getAudiences().stream()
                            .anyMatch(audience -> entityId.equals(audience.getURI())));

    if (!forUs) {
      throw refused("wrong Audience");
    }

    return notOnOrAfter;
  }

  private static void checkValidity(
      final @Nullable Instant notBefore, final Instant notOnOrAfter, final Instant now) {

    if (notBefore != null && now.plus(SsoProtocolConstants.CLOCK_SKEW).isBefore(notBefore)) {
      throw refused("not yet valid");
    }

    if (!now.minus(SsoProtocolConstants.CLOCK_SKEW).isBefore(notOnOrAfter)) {
      throw refused("expired");
    }
  }

  private static Instant checkSubject(
      final SamlConnectionInfo connection,
      final Assertion assertion,
      final String inResponseTo,
      final Instant now) {

    final var subject = assertion.getSubject();

    if (subject == null) {
      throw refused("no Subject");
    }

    final var acs = connection.acsUrl();

    return subject.getSubjectConfirmations().stream()
        .filter(confirmation -> BEARER.equals(confirmation.getMethod()))
        .map(SubjectConfirmation::getSubjectConfirmationData)
        .filter(Objects::nonNull)
        .filter(data -> acs.equals(data.getRecipient()))
        .filter(
            data -> data.getInResponseTo() == null || inResponseTo.equals(data.getInResponseTo()))
        .map(data -> data.getNotOnOrAfter())
        .filter(
            until -> until != null && now.minus(SsoProtocolConstants.CLOCK_SKEW).isBefore(until))
        .findFirst()
        .orElseThrow(() -> refused("no valid bearer SubjectConfirmation"));
  }

  private static void checkIssuer(
      final @Nullable Issuer issuer, final String entityId, final boolean optional) {

    if (issuer == null && optional) {
      return;
    }

    if (issuer == null || !entityId.equals(issuer.getValue())) {
      throw refused("wrong Issuer");
    }
  }

  private static SsoClaims claims(final SamlConnectionInfo connection, final Assertion assertion) {

    final var nameId = nameIdOf(assertion);
    final var attributes =
        assertion.getAttributeStatements().stream()
            .flatMap(statement -> statement.getAttributes().stream())
            .toList();
    final var email = email(nameId, attributes);

    if (email == null || email.indexOf('@') < 1) {
      throw new SsoProtocolException(SsoFailure.EMAIL_NOT_VERIFIED, "no address");
    }

    final var normalized = email.strip().toLowerCase(Locale.ROOT);
    // A transient NameID changes with every sign-in, so the address is the stable subject then.
    final var subject =
        NameIDType.TRANSIENT.equals(nameId.getFormat())
            ? normalized
            : Objects.requireNonNull(nameId.getValue()).strip();

    return new SsoClaims(
        subject,
        normalized,
        first(attributes, NAME_ATTRIBUTES),
        groups(attributes, connection.groupsAttribute()));
  }

  private static NameID nameIdOf(final Assertion assertion) {

    final var nameId = Objects.requireNonNull(assertion.getSubject()).getNameID();
    final var value = nameId == null ? null : nameId.getValue();

    if (nameId == null || value == null || value.isBlank()) {
      throw refused("no NameID");
    }

    return nameId;
  }

  private static @Nullable String email(final NameID nameId, final List<Attribute> attributes) {

    if (NameIDType.EMAIL.equals(nameId.getFormat())) {
      return nameId.getValue();
    }

    return first(attributes, EMAIL_ATTRIBUTES);
  }

  private static @Nullable String first(final List<Attribute> attributes, final Set<String> names) {

    return attributes.stream()
        .filter(attribute -> named(attribute, names))
        .flatMap(attribute -> values(attribute).stream())
        .findFirst()
        .orElse(null);
  }

  private static List<String> groups(
      final List<Attribute> attributes, final @Nullable String groupsAttribute) {

    if (groupsAttribute == null || groupsAttribute.isBlank()) {
      return List.of();
    }

    return attributes.stream()
        .filter(attribute -> named(attribute, Set.of(groupsAttribute.toLowerCase(Locale.ROOT))))
        .flatMap(attribute -> values(attribute).stream())
        .toList();
  }

  private static boolean named(final Attribute attribute, final Set<String> names) {
    return Stream.of(attribute.getName(), attribute.getFriendlyName())
        .filter(Objects::nonNull)
        .map(name -> name.toLowerCase(Locale.ROOT))
        .anyMatch(names::contains);
  }

  private static List<String> values(final Attribute attribute) {

    final var values = new ArrayList<String>();

    for (final XMLObject value : attribute.getAttributeValues()) {
      final var dom = value.getDOM();
      final var text = dom == null ? null : dom.getTextContent();

      if (text != null && !text.isBlank()) {
        values.add(text.strip());
      }
    }

    return values;
  }

  private static int count(final Document document, final String namespace, final String name) {
    return document.getElementsByTagNameNS(namespace, name).getLength();
  }

  private static boolean hasDuplicateIds(final Document document) {

    final var ids = new HashSet<String>();
    final var elements = document.getElementsByTagNameNS("*", "*");

    for (var i = 0; i < elements.getLength(); i++) {
      final var element = (Element) elements.item(i);

      for (final var name : List.of("ID", "Id", "id")) {
        if (element.hasAttribute(name) && !ids.add(element.getAttribute(name))) {
          return true;
        }
      }
    }

    return false;
  }

  private static Response unmarshal(final Element root) {

    final var unmarshaller =
        XMLObjectProviderRegistrySupport.getUnmarshallerFactory().getUnmarshaller(root);

    try {
      if (unmarshaller != null && unmarshaller.unmarshall(root) instanceof Response response) {
        return response;
      }
    } catch (final UnmarshallingException _) {
      // Refused below.
    }

    throw refused("not a SAML Response");
  }

  private static <T extends XMLObject> T build(final QName name, final Class<T> type) {
    return type.cast(
        XMLObjectProviderRegistrySupport.getBuilderFactory().ensureBuilder(name).buildObject(name));
  }

  private static byte[] marshal(final XMLObject object) {
    try {
      final var element =
          Objects.requireNonNull(
                  XMLObjectProviderRegistrySupport.getMarshallerFactory().getMarshaller(object))
              .marshall(object);
      return SerializeSupport.nodeToString(element).getBytes(StandardCharsets.UTF_8);
    } catch (final MarshallingException e) {
      throw new IllegalStateException("The AuthnRequest cannot be written", e);
    }
  }

  private static byte[] deflate(final byte[] bytes) {

    final var deflater = new Deflater(Deflater.DEFLATED, true);
    final var out = new ByteArrayOutputStream();

    try (var stream = new DeflaterOutputStream(out, deflater)) {
      stream.write(bytes);
    } catch (final IOException e) {
      throw new IllegalStateException("The AuthnRequest cannot be deflated", e);
    } finally {
      deflater.end();
    }

    return out.toByteArray();
  }

  private String sign(final String query) {
    try {
      final var signer = Signature.getInstance("SHA256withRSA");
      signer.initSign(this.keys.signingKey());
      signer.update(query.getBytes(StandardCharsets.UTF_8));
      return Base64.getEncoder().encodeToString(signer.sign());
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("The AuthnRequest cannot be signed", e);
    }
  }

  private static String encode(final String value) {
    return URLEncoder.encode(value, StandardCharsets.UTF_8);
  }

  private static SsoProtocolException refused(final String reason) {
    return new SsoProtocolException(SsoFailure.TOKEN_INVALID, reason);
  }

  /** {@code value} escaped for an XML attribute. */
  static String escape(final String value) {
    return value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&#39;");
  }
}
