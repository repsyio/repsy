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

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.PKCS8EncodedKeySpec;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * The SAML service provider key: one RSA key pair, in PEM (the key in PKCS#8), that signs every
 * {@code AuthnRequest} and is published in the SP metadata. Without it SAML is off. A key that is
 * set but cannot be read throws: a broken key must never look like "SAML off".
 *
 * <p>Rotation: set the next key and certificate, so the metadata publishes both certificates; once
 * the identity providers have the new one, make it the signing pair and clear the next one.
 */
public class SamlKeyService {

  private final @Nullable PrivateKey signingKey;
  private final List<X509Certificate> certificates;

  public SamlKeyService(
      final @Nullable String signingKey,
      final @Nullable String signingCertificate,
      final @Nullable String nextSigningKey,
      final @Nullable String nextSigningCertificate) {

    if (isBlank(signingKey) || isBlank(signingCertificate)) {
      this.signingKey = null;
      this.certificates = List.of();
      return;
    }

    final var published = new ArrayList<X509Certificate>();
    published.add(certificate(signingCertificate));

    if (!isBlank(nextSigningKey) && !isBlank(nextSigningCertificate)) {
      privateKey(nextSigningKey);
      published.add(certificate(nextSigningCertificate));
    }

    this.signingKey = privateKey(signingKey);
    this.certificates = List.copyOf(published);
  }

  /** Whether SAML is on: the key pair is set. */
  public boolean isConfigured() {
    return this.signingKey != null;
  }

  /** The key that signs the {@code AuthnRequest}s. */
  public PrivateKey signingKey() {

    if (this.signingKey == null) {
      throw new IllegalStateException("The SAML service provider key is not configured");
    }

    return this.signingKey;
  }

  /** The certificates the SP metadata publishes: the current one, then the next one. */
  public List<X509Certificate> certificates() {
    return this.certificates;
  }

  private static boolean isBlank(final @Nullable String value) {
    return value == null || value.isBlank();
  }

  private static PrivateKey privateKey(final @Nullable String pem) {

    try {
      final var der = Base64.getMimeDecoder().decode(stripPem(String.valueOf(pem)));
      return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
    } catch (final GeneralSecurityException | IllegalArgumentException e) {
      throw new IllegalStateException("The SAML service provider key is not an RSA PKCS#8 PEM", e);
    }
  }

  private static X509Certificate certificate(final @Nullable String pem) {

    try {
      return (X509Certificate)
          CertificateFactory.getInstance("X.509")
              .generateCertificate(
                  new ByteArrayInputStream(
                      String.valueOf(pem).getBytes(StandardCharsets.US_ASCII)));
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("The SAML service provider certificate is not a PEM", e);
    }
  }

  private static String stripPem(final String pem) {
    return pem.replaceAll("-----(BEGIN|END) [A-Z ]+-----", "").replaceAll("\\s", "");
  }
}
