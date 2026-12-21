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
package io.repsy.os.shared.sso.utils;

import io.repsy.libs.sso.http.SsoUrlUtils;
import io.repsy.libs.sso.saml.SamlCertificateUtils;
import io.repsy.os.generated.model.SsoConnectionForm;
import io.repsy.os.generated.model.SsoProtocol;
import io.repsy.os.shared.sso.constants.SsoConstants;
import jakarta.validation.ValidationException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/**
 * Checks an SSO connection form (RPS-2930). A missing or malformed field is a {@code 400
 * validationError}: an OIDC connection needs an https issuer and a client id (and a client secret,
 * unless one is stored already); a SAML connection needs the identity provider's entity id, an
 * https sign-in URL and at least one X.509 certificate in PEM, and an https metadata URL when it
 * has one. An IdP URL may be http when its host is one of {@code SSO_HTTP_ALLOWED_HOSTS} (a test
 * IdP, RPS-2940). The allowed e-mail domains are domain names (no DNS check, decision 3 of
 * RPS-2928).
 */
public final class SsoConnectionValidationUtils {

  private static final Pattern LABEL = Pattern.compile("[a-z0-9-]{1,63}");

  private SsoConnectionValidationUtils() {}

  /**
   * Checks {@code form}.
   *
   * @param httpHosts the hosts whose IdP URLs may be plain http, lower case ({@code
   *     repsy.sso.http.allowed-hosts}); empty in production
   */
  public static void validate(
      final SsoConnectionForm form, final boolean secretStored, final Set<String> httpHosts) {

    if (form.getProtocol() == SsoProtocol.OIDC) {
      requireIdpUrl(form.getIssuer(), "issuer", httpHosts);
      requireText(form.getClientId(), "clientId");

      if (!secretStored) {
        requireText(form.getClientSecret(), "clientSecret");
      }

      return;
    }

    requireText(form.getIdpEntityId(), "idpEntityId");
    requireIdpUrl(form.getIdpSsoUrl(), "idpSsoUrl", httpHosts);

    if (SamlCertificateUtils.parse(requireText(form.getIdpCertificates(), "idpCertificates"))
        .isEmpty()) {
      throw invalid("idpCertificates");
    }

    final var metadataUrl = form.getIdpMetadataUrl();

    if (metadataUrl != null && !metadataUrl.isBlank()) {
      requireIdpUrl(metadataUrl, "idpMetadataUrl", httpHosts);
    }
  }

  /**
   * The allowed domains of {@code domains}: trimmed, in lower case, without duplicates, in the
   * order given.
   *
   * @throws ValidationException when one is not a domain name or there are too many
   */
  public static List<String> allowedDomains(final @Nullable List<String> domains) {

    if (domains == null) {
      return List.of();
    }

    final Set<String> result = new LinkedHashSet<>();

    for (final var domain : domains) {
      final var normalized = domain == null ? "" : domain.strip().toLowerCase(Locale.ROOT);

      if (!isDomain(normalized)) {
        throw invalid("allowedDomains");
      }

      result.add(normalized);
    }

    if (result.size() > SsoConstants.MAX_ALLOWED_DOMAINS) {
      throw invalid("allowedDomains");
    }

    return List.copyOf(result);
  }

  /** A domain name of two labels or more: letters, digits and inner hyphens, at most 253 long. */
  static boolean isDomain(final String text) {

    if (text.isEmpty() || text.length() > SsoConstants.MAX_DOMAIN_LENGTH) {
      return false;
    }

    final var labels = text.split("\\.", -1);

    if (labels.length < 2) {
      return false;
    }

    for (final var label : labels) {
      if (!isLabel(label)) {
        return false;
      }
    }

    return true;
  }

  private static boolean isLabel(final String label) {
    return LABEL.matcher(label).matches() && !label.startsWith("-") && !label.endsWith("-");
  }

  private static String requireText(final @Nullable String value, final String field) {

    if (value == null || value.isBlank()) {
      throw invalid(field);
    }

    return value;
  }

  private static void requireIdpUrl(
      final @Nullable String value, final String field, final Set<String> httpHosts) {

    if (!SsoUrlUtils.isIdpUrl(requireText(value, field), httpHosts)) {
      throw invalid(field);
    }
  }

  private static ValidationException invalid(final String field) {
    return new ValidationException("SSO connection field is missing or invalid: " + field);
  }
}
