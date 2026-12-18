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

import io.repsy.libs.sso.saml.SamlCertificateUtils;
import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import javax.xml.namespace.QName;
import net.shibboleth.shared.xml.SerializeSupport;
import org.jspecify.annotations.Nullable;
import org.opensaml.core.xml.XMLObject;
import org.opensaml.core.xml.config.XMLObjectProviderRegistrySupport;
import org.opensaml.core.xml.io.MarshallingException;
import org.opensaml.core.xml.schema.XSString;
import org.opensaml.saml.common.SAMLVersion;
import org.opensaml.saml.common.xml.SAMLConstants;
import org.opensaml.saml.saml2.core.Assertion;
import org.opensaml.saml.saml2.core.Attribute;
import org.opensaml.saml.saml2.core.AttributeStatement;
import org.opensaml.saml.saml2.core.AttributeValue;
import org.opensaml.saml.saml2.core.Audience;
import org.opensaml.saml.saml2.core.AudienceRestriction;
import org.opensaml.saml.saml2.core.Conditions;
import org.opensaml.saml.saml2.core.Issuer;
import org.opensaml.saml.saml2.core.NameID;
import org.opensaml.saml.saml2.core.NameIDType;
import org.opensaml.saml.saml2.core.Response;
import org.opensaml.saml.saml2.core.Status;
import org.opensaml.saml.saml2.core.StatusCode;
import org.opensaml.saml.saml2.core.Subject;
import org.opensaml.saml.saml2.core.SubjectConfirmation;
import org.opensaml.saml.saml2.core.SubjectConfirmationData;
import org.opensaml.security.x509.BasicX509Credential;
import org.opensaml.xmlsec.signature.Signature;
import org.opensaml.xmlsec.signature.support.SignatureConstants;
import org.opensaml.xmlsec.signature.support.SignatureException;
import org.opensaml.xmlsec.signature.support.Signer;

/**
 * A SAML identity provider for the tests: it builds and signs the responses a real IdP would post,
 * and every way of getting one wrong. OpenSAML must be initialized ({@link
 * io.repsy.libs.sso.saml.OpenSamlUtils#parserPool()}). A copy of the one of {@code libs/sso}.
 */
public final class TestSamlIdentityProvider {

  public static final String ENTITY_ID = "https://idp.saml.example.test";
  public static final String SSO_URL = "https://idp.saml.example.test/sso";

  private final BasicX509Credential credential;
  private final BasicX509Credential otherCredential;

  /** What a response says; the defaults are a good one. */
  public static final class Options {
    public String nameIdFormat = NameIDType.PERSISTENT;
    public @Nullable String email;
    public @Nullable String destination;
    public @Nullable String audience;
    public @Nullable String recipient;
    public String issuer = ENTITY_ID;
    public Instant notOnOrAfter = Instant.now().plus(Duration.ofMinutes(5));
    public String assertionId = "_" + UUID.randomUUID();
    public boolean signResponse = true;
    public boolean signAssertion = true;
    public boolean signWithOtherKey;
    public String status = StatusCode.SUCCESS;
    public List<String> groups = List.of("developers");
    public String signatureAlgorithm = SignatureConstants.ALGO_ID_SIGNATURE_RSA_SHA256;
    public Instant notBefore = Instant.now().minusSeconds(30);
    public boolean withConditions = true;
  }

  public TestSamlIdentityProvider() {
    this.credential = credential("idp");
    this.otherCredential = credential("other");
  }

  /** The IdP's signing certificate, PEM. */
  public String certificatePem() {
    return SamlCertificateUtils.toPem(List.of(this.credential.getEntityCertificate()));
  }

  /** The IdP's metadata document. */
  public String metadata(final String entityId, final String ssoUrl) {
    return """
        <md:EntityDescriptor xmlns:md="urn:oasis:names:tc:SAML:2.0:metadata" \
        xmlns:ds="http://www.w3.org/2000/09/xmldsig#" entityID="%s">
          <md:IDPSSODescriptor protocolSupportEnumeration="urn:oasis:names:tc:SAML:2.0:protocol">
            <md:KeyDescriptor use="signing"><ds:KeyInfo><ds:X509Data><ds:X509Certificate>%s\
        </ds:X509Certificate></ds:X509Data></ds:KeyInfo></md:KeyDescriptor>
            <md:SingleSignOnService Binding="%s" Location="%s"/>
          </md:IDPSSODescriptor>
        </md:EntityDescriptor>
        """
        .formatted(
            entityId, base64(this.credential), SAMLConstants.SAML2_REDIRECT_BINDING_URI, ssoUrl);
  }

  /** The id of the {@code AuthnRequest} in the {@code SAMLRequest} of a redirect. */
  public static String requestId(final String samlRequest) {
    try (var in =
        new InflaterInputStream(
            new ByteArrayInputStream(Base64.getDecoder().decode(samlRequest)),
            new Inflater(true))) {
      final var xml = new String(in.readAllBytes(), StandardCharsets.UTF_8);
      final var start = xml.indexOf(" ID=\"") + 5;
      return xml.substring(start, xml.indexOf('"', start));
    } catch (final java.io.IOException e) {
      throw new IllegalStateException(e);
    }
  }

  /** A base64 {@code SAMLResponse} for the request {@code requestId} at {@code acsUrl}. */
  public String response(
      final String requestId,
      final String acsUrl,
      final String spEntityId,
      final String nameId,
      final Consumer<Options> change) {
    return Base64.getEncoder()
        .encodeToString(
            this.responseXml(requestId, acsUrl, spEntityId, nameId, change)
                .getBytes(StandardCharsets.UTF_8));
  }

  /** The XML of {@link #response}. */
  public String responseXml(
      final String requestId,
      final String acsUrl,
      final String spEntityId,
      final String nameId,
      final Consumer<Options> change) {

    final var options = new Options();
    change.accept(options);
    final var now = Instant.now();

    final Response response = build(Response.DEFAULT_ELEMENT_NAME);
    response.setID("_" + UUID.randomUUID());
    response.setVersion(SAMLVersion.VERSION_20);
    response.setIssueInstant(now);
    response.setInResponseTo(requestId);
    response.setDestination(options.destination == null ? acsUrl : options.destination);
    response.setIssuer(issuer(options.issuer));
    final Status status = build(Status.DEFAULT_ELEMENT_NAME);
    final StatusCode code = build(StatusCode.DEFAULT_ELEMENT_NAME);
    code.setValue(options.status);
    status.setStatusCode(code);
    response.setStatus(status);

    final Assertion assertion = build(Assertion.DEFAULT_ELEMENT_NAME);
    assertion.setID(options.assertionId);
    assertion.setVersion(SAMLVersion.VERSION_20);
    assertion.setIssueInstant(now);
    assertion.setIssuer(issuer(options.issuer));

    final NameID name = build(NameID.DEFAULT_ELEMENT_NAME);
    name.setFormat(options.nameIdFormat);
    name.setValue(nameId);
    final SubjectConfirmationData data = build(SubjectConfirmationData.DEFAULT_ELEMENT_NAME);
    data.setRecipient(options.recipient == null ? acsUrl : options.recipient);
    data.setInResponseTo(requestId);
    data.setNotOnOrAfter(options.notOnOrAfter);
    final SubjectConfirmation confirmation = build(SubjectConfirmation.DEFAULT_ELEMENT_NAME);
    confirmation.setMethod(SubjectConfirmation.METHOD_BEARER);
    confirmation.setSubjectConfirmationData(data);
    final Subject subject = build(Subject.DEFAULT_ELEMENT_NAME);
    subject.setNameID(name);
    subject.getSubjectConfirmations().add(confirmation);
    assertion.setSubject(subject);

    final Audience audience = build(Audience.DEFAULT_ELEMENT_NAME);
    audience.setURI(options.audience == null ? spEntityId : options.audience);
    final AudienceRestriction restriction = build(AudienceRestriction.DEFAULT_ELEMENT_NAME);
    restriction.getAudiences().add(audience);
    final Conditions conditions = build(Conditions.DEFAULT_ELEMENT_NAME);
    conditions.setNotBefore(options.notBefore);
    conditions.setNotOnOrAfter(options.notOnOrAfter);
    conditions.getAudienceRestrictions().add(restriction);
    if (options.withConditions) {
      assertion.setConditions(conditions);
    }

    if (options.email != null) {
      final AttributeStatement statement = build(AttributeStatement.DEFAULT_ELEMENT_NAME);
      statement.getAttributes().add(attribute("email", options.email));
      statement.getAttributes().add(attribute("displayName", "Ada Lovelace"));
      statement.getAttributes().add(attribute("groups", options.groups));
      assertion.getAttributeStatements().add(statement);
    }

    response.getAssertions().add(assertion);

    final var signing = options.signWithOtherKey ? this.otherCredential : this.credential;
    final var assertionSignature =
        options.signAssertion ? signature(signing, options.signatureAlgorithm) : null;
    final var responseSignature =
        options.signResponse ? signature(signing, options.signatureAlgorithm) : null;
    assertion.setSignature(assertionSignature);
    response.setSignature(responseSignature);

    try {
      final var element =
          XMLObjectProviderRegistrySupport.getMarshallerFactory()
              .getMarshaller(response)
              .marshall(response);
      if (assertionSignature != null) {
        Signer.signObject(assertionSignature);
      }
      if (responseSignature != null) {
        Signer.signObject(responseSignature);
      }
      return SerializeSupport.nodeToString(element);
    } catch (final MarshallingException | SignatureException e) {
      throw new IllegalStateException(e);
    }
  }

  private static Signature signature(final BasicX509Credential credential, final String algorithm) {
    final Signature signature = build(Signature.DEFAULT_ELEMENT_NAME);
    signature.setSigningCredential(credential);
    signature.setSignatureAlgorithm(algorithm);
    signature.setCanonicalizationAlgorithm(SignatureConstants.ALGO_ID_C14N_EXCL_OMIT_COMMENTS);
    return signature;
  }

  private static Issuer issuer(final String value) {
    final Issuer issuer = build(Issuer.DEFAULT_ELEMENT_NAME);
    issuer.setValue(value);
    return issuer;
  }

  private static Attribute attribute(final String name, final String value) {
    return attribute(name, List.of(value));
  }

  private static Attribute attribute(final String name, final List<String> values) {
    final Attribute attribute = build(Attribute.DEFAULT_ELEMENT_NAME);
    attribute.setName(name);
    for (final var value : values) {
      final XSString text =
          XMLObjectProviderRegistrySupport.getBuilderFactory()
              .<XSString>ensureBuilder(XSString.TYPE_NAME)
              .buildObject(AttributeValue.DEFAULT_ELEMENT_NAME, XSString.TYPE_NAME);
      text.setValue(value);
      attribute.getAttributeValues().add(text);
    }
    return attribute;
  }

  private static <T extends XMLObject> T build(final QName name) {
    return XMLObjectProviderRegistrySupport.getBuilderFactory()
        .<T>ensureBuilder(name)
        .buildObject(name);
  }

  private static String base64(final BasicX509Credential credential) {
    try {
      return Base64.getEncoder().encodeToString(credential.getEntityCertificate().getEncoded());
    } catch (final java.security.cert.CertificateEncodingException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The test key pair {@code idp} or {@code other} of {@link SamlTestKeys}. */
  private static BasicX509Credential credential(final String name) {
    final var key = "idp".equals(name) ? SamlTestKeys.IDP_KEY : SamlTestKeys.OTHER_KEY;
    final var pem =
        "idp".equals(name) ? SamlTestKeys.IDP_CERTIFICATE : SamlTestKeys.OTHER_CERTIFICATE;
    try {
      final var privateKey =
          KeyFactory.getInstance("RSA")
              .generatePrivate(
                  new PKCS8EncodedKeySpec(
                      Base64.getMimeDecoder()
                          .decode(
                              key.replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").strip())));
      return new BasicX509Credential(SamlCertificateUtils.parse(pem).getFirst(), privateKey);
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException(e);
    }
  }
}
