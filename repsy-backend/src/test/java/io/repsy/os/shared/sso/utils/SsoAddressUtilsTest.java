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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Set;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("SsoAddressUtils")
class SsoAddressUtilsTest {

  private static InetAddress[] address(final String literal) throws UnknownHostException {
    return new InetAddress[] {InetAddress.getByName(literal)};
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "127.0.0.1",
        "10.1.2.3",
        "172.16.0.1",
        "172.31.255.255",
        "192.168.1.1",
        "169.254.169.254",
        "100.64.0.1",
        "0.0.0.0",
        "224.0.0.1",
        "255.255.255.255",
        "::1",
        "::",
        "fd00::1",
        "fe80::1",
        "ff02::1",
        "::ffff:10.0.0.1"
      })
  @DisplayName("a loopback, private, link-local or multicast address is forbidden")
  void forbidsNonPublicAddresses(final String literal) throws UnknownHostException {
    assertThat(SsoAddressUtils.isForbidden(InetAddress.getByName(literal))).isTrue();
  }

  @ParameterizedTest
  @ValueSource(strings = {"8.8.8.8", "172.32.0.1", "100.128.0.1", "2606:4700::1111"})
  @DisplayName("a public address is allowed")
  void allowsPublicAddresses(final String literal) throws UnknownHostException {
    assertThat(SsoAddressUtils.isForbidden(InetAddress.getByName(literal))).isFalse();
  }

  @Test
  @DisplayName("the resolver refuses a host of a non-public address unless it is allow-listed")
  void resolverRefusesNonPublicHosts() throws UnknownHostException {
    final var resolver =
        SsoAddressUtils.publicOnly(
            host -> address(host.startsWith("idp") ? "8.8.8.8" : "127.0.0.1"), Set.of("local"));

    assertThat(resolver.resolve("idp.example.com")).hasSize(1);
    assertThat(resolver.resolve("LOCAL")).hasSize(1);
    assertThat(resolver.resolveCanonicalHostname("idp.example.com")).isEqualTo("idp.example.com");
    assertThatThrownBy(() -> resolver.resolve("metadata.internal"))
        .isInstanceOf(UnknownHostException.class);
  }
}
