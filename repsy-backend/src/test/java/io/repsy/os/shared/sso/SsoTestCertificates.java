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

/** A self-signed test-only X.509 certificate in PEM, the certificate of a SAML IdP in the tests. */
public final class SsoTestCertificates {

  public static final String IDP_CERTIFICATE =
      String.join(
              "\n",
              "-----BEGIN CERTIFICATE-----",
              "MIIDFTCCAf2gAwIBAgIUHwb+SrJJ3LulrPvOIUPLOwFz3BAwDQYJKoZIhvcNAQEL",
              "BQAwGTEXMBUGA1UEAwwOcmVwc3ktdGVzdC1pZHAwIBcNMjYxMjE4MTIxMTA2WhgP",
              "MjEyNjExMjQxMjExMDZaMBkxFzAVBgNVBAMMDnJlcHN5LXRlc3QtaWRwMIIBIjAN",
              "BgkqhkiG9w0BAQEFAAOCAQ8AMIIBCgKCAQEAz2M8Xr4nsnnp9OPlKxXtkbIXkhq1",
              "guPgZH7BkDSCBJbKXjFVCTJdpj4WW5Ubzqd3kQ84+KN6GhzHgxhPaYrayozXNbBb",
              "MMqa60WxlvuFk7Y5ynoUMl3D5dmVuuxNV36PjJyguWa5jHbjnoaFWWY7cKMwMzmE",
              "8RlQIVSIr4oXg7+FLWLOykHWACS/iaJLA7eID5cldl0NUBLeaDLGGxpHwl/11KD/",
              "bYhXCLornBy+PlgGosV0s0uulqsJaa3dwQKQG0GFx1AdcV3AfMEJiMlkTRDX44tr",
              "lxXuZb9WOyjXn1TWvvZ8WG+OG7MnR0OCtMze5l+MRhe99YsrszoKfLA34QIDAQAB",
              "o1MwUTAdBgNVHQ4EFgQUNztM4aRkV6zfS8MpMeRtp/GvJgswHwYDVR0jBBgwFoAU",
              "NztM4aRkV6zfS8MpMeRtp/GvJgswDwYDVR0TAQH/BAUwAwEB/zANBgkqhkiG9w0B",
              "AQsFAAOCAQEANmupA17/EHCEiITo4RMv0c5KM3B3pgBjrW0PN8700zZBCKrF9oKC",
              "dz4ANw4WxZO30MRR/kqbIlNwyuMAWBPjdCsFou4ZsyMqV9Ep6rX64+6QLLLmWS7I",
              "iwEJZWebxLavnc103lJCN15gfCTGTGyb/Y6+RHmbSHHxpvVR07QAIWdUu8zgtoOJ",
              "PDpMH+JQygQFj9w67IIjsapf8g2WV2OTHdcActTbta6Wy5fllfFPTEU//25S09lN",
              "QG/tEXs7XyregaoGZyApm9zN9idHfmH9LGXpB1akL0eD94FDVuxionEKWjQtzKcM",
              "llLfQp5TfsAdag/eApvw6yFwVn9xRVHxlQ==",
              "-----END CERTIFICATE-----")
          + "\n";

  private SsoTestCertificates() {}
}
