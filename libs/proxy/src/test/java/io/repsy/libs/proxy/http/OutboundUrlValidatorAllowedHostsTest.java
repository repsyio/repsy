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
package io.repsy.libs.proxy.http;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import java.net.InetAddress;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The hosts that skip the address check. */
class OutboundUrlValidatorAllowedHostsTest {

  private static final String CAPTURE_URL = "http://172.19.0.1:4321/repsy-e2e-webhook";

  private static OutboundUrlValidator validator(final List<String> allowedHosts) {

    return new OutboundUrlValidator(host -> new InetAddress[0], allowedHosts);
  }

  @Test
  void defaultStillRejectsPrivateHosts() {

    final var validator = validator(List.of());

    assertThatThrownBy(() -> validator.validate(CAPTURE_URL))
        .isInstanceOf(BadRequestException.class)
        .hasMessage(OutboundUrlValidator.NOT_ALLOWED);
  }

  @Test
  void allowListedHostIsAccepted() {

    final var validator = validator(List.of("172.19.0.1"));

    assertThatCode(() -> validator.validate(CAPTURE_URL)).doesNotThrowAnyException();
  }

  @Test
  void allowListMatchesTheHostOnlyAndIgnoresCase() {

    final var validator = validator(List.of("Host.Docker.Internal"));

    assertThatCode(() -> validator.validate("http://host.docker.internal:1/x"))
        .doesNotThrowAnyException();
    // another private host is still refused, and so is the metadata service
    assertThatThrownBy(() -> validator.validate("http://10.0.0.5/x"))
        .isInstanceOf(BadRequestException.class);
    assertThatThrownBy(() -> validator.validate("http://169.254.169.254/x"))
        .isInstanceOf(BadRequestException.class);
  }

  @Test
  void allowListDoesNotWaiveTheUrlShapeChecks() {

    final var validator = validator(List.of("172.19.0.1"));

    assertThatThrownBy(() -> validator.validate("ftp://172.19.0.1/x"))
        .isInstanceOf(BadRequestException.class)
        .hasMessage(OutboundUrlValidator.INVALID_URL);
    assertThatThrownBy(() -> validator.validate("http://user:pw@172.19.0.1/x"))
        .isInstanceOf(BadRequestException.class)
        .hasMessage(OutboundUrlValidator.INVALID_URL);
  }
}
