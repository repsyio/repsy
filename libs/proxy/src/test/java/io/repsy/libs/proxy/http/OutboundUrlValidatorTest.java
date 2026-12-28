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
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OutboundUrlValidatorTest {

  private static final Map<String, String[]> DNS =
      Map.of(
          "repo.example.com", new String[] {"93.184.216.34"},
          "dual.example.com", new String[] {"93.184.216.34", "10.0.0.5"},
          "internal-alias.example.com", new String[] {"192.168.1.10"},
          "v6.example.com", new String[] {"2606:2800:220:1:248:1893:25c8:1946"},
          "v6-private.example.com", new String[] {"fd12:3456:789a::1"},
          "rebind.example.com", new String[] {"169.254.169.254"});

  private final OutboundUrlValidator validator =
      new OutboundUrlValidator(
          host -> {
            final var ips = DNS.get(host);

            if (ips == null) {
              throw new IllegalArgumentException("unknown host " + host);
            }

            try {
              final var result = new InetAddress[ips.length];

              for (int i = 0; i < ips.length; i++) {
                result[i] = InetAddress.getByName(ips[i]);
              }

              return result;
            } catch (final java.net.UnknownHostException e) {
              throw new IllegalStateException(e);
            }
          },
          List.of());

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://repo.example.com/maven2/",
        "http://repo.example.com:8081/repo",
        "https://REPO.example.com./x",
        "https://v6.example.com/",
        "https://93.184.216.34/maven2",
        "http://[2606:2800:220:1:248:1893:25c8:1946]/",
        "https://172.32.0.1/",
        "https://100.63.255.255/",
        "https://registry-1.docker.io",
        "https://proxy.example.invalid/upstream",
        "http://unknown.example.com/"
      })
  @DisplayName("public targets are accepted")
  void acceptsPublicTargets(final String url) {
    final var accepted =
        url.contains("docker.io")
            ? new OutboundUrlValidator(host -> new InetAddress[] {addr("34.226.69.105")}, List.of())
            : this.validator;

    assertThatCode(() -> accepted.validate(url)).doesNotThrowAnyException();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://127.0.0.1/",
        "http://127.255.255.254:8080/",
        "http://localhost/",
        "http://LOCALHOST:5432/",
        "http://app.localhost/",
        "http://printer.local/",
        "http://metadata.google.internal/computeMetadata/v1/",
        "http://10.0.0.1/",
        "http://172.16.0.1/",
        "http://172.31.255.255/",
        "http://192.168.0.1/",
        "http://169.254.169.254/latest/meta-data/",
        "http://169.254.0.1/",
        "http://100.100.100.200/",
        "http://100.64.0.1/",
        "http://0.0.0.0/",
        "http://0/",
        "http://224.0.0.1/",
        "http://255.255.255.255/",
        "http://198.18.0.1/",
        "http://[::1]/",
        "http://[::]/",
        "http://[::ffff:127.0.0.1]/",
        "http://[::ffff:7f00:1]/",
        "http://[::ffff:a9fe:a9fe]/",
        "http://[::127.0.0.1]/",
        "http://[64:ff9b::7f00:1]/",
        "http://[2002:7f00:1::]/",
        "http://[2002:a9fe:a9fe::1]/",
        "http://[fe80::1]/",
        "http://[fd00:ec2::254]/",
        "http://[fc00::1]/",
        "http://[ff02::1]/",
        "http://[fec0::1]/",
        "http://[2001:db8::1]/",
        "http://2130706433/",
        "http://0x7f000001/",
        "http://0x7f.0.0.1/",
        "http://0177.0.0.1/",
        "http://127.1/",
        "http://127.0.1/",
        "http://017700000001/",
        "http://0xa9fea9fe/",
        "http://2852039166/",
        "http://localhost./",
        "http://dual.example.com/",
        "http://internal-alias.example.com/",
        "http://v6-private.example.com/",
        "http://rebind.example.com/"
      })
  @DisplayName("private, loopback, link-local and metadata targets are refused")
  void refusesInternalTargets(final String url) {
    assertThatThrownBy(() -> this.validator.validate(url)).isInstanceOf(BadRequestException.class);
  }

  @Test
  @DisplayName("a forbidden target is outboundUrlNotAllowed")
  void forbiddenTargetCode() {
    assertThatThrownBy(() -> this.validator.validate("http://169.254.169.254/"))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining(OutboundUrlValidator.NOT_ALLOWED);
    assertThatThrownBy(() -> this.validator.validate("http://rebind.example.com/"))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining(OutboundUrlValidator.NOT_ALLOWED);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        "   ",
        "repo.example.com/maven2",
        "ftp://repo.example.com/",
        "file:///etc/passwd",
        "gopher://repo.example.com/",
        "javascript:alert(1)",
        "https:///path",
        "https://",
        "http://user:pass@repo.example.com/",
        "http://repo.example.com@127.0.0.1/",
        "http://[::1%25eth0]/",
        "http://[not-an-ip]/",
        "http://256.256.256.256/",
        "http://0x/",
        "http://1.2.3.4.5/",
        "http://repo example.com/",
        "http://repo.example.com/\n"
      })
  @DisplayName("not usable URLs are refused")
  void refusesMalformedUrls(final String url) {
    assertThatThrownBy(() -> this.validator.validate(url)).isInstanceOf(BadRequestException.class);
  }

  @Test
  @DisplayName("a URL above 2048 characters is refused")
  void refusesOverlongUrl() {
    final var url = "https://repo.example.com/" + "a".repeat(2048);

    assertThatThrownBy(() -> this.validator.validate(url))
        .isInstanceOf(BadRequestException.class)
        .hasMessageContaining(OutboundUrlValidator.INVALID_URL);
  }

  private static InetAddress addr(final String ip) {
    try {
      return InetAddress.getByName(ip);
    } catch (final java.net.UnknownHostException e) {
      throw new IllegalStateException(e);
    }
  }
}
