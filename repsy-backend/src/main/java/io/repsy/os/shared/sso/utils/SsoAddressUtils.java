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

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import lombok.experimental.UtilityClass;
import org.apache.hc.client5.http.DnsResolver;

/**
 * The address check of the calls to an IdP (RPS-2931): the admin types the issuer, so the server
 * must not be made to call itself or the network it runs in (SSRF). The check runs on the addresses
 * the name resolves to, which are the ones that are dialled.
 */
@UtilityClass
public class SsoAddressUtils {

  /** The name resolution the client dials; tests replace it. */
  @FunctionalInterface
  public interface Resolver {
    InetAddress[] resolve(String host) throws UnknownHostException;
  }

  /** Loopback, private, link-local, shared, reserved, documentation and multicast ranges. */
  private static final List<Cidr> FORBIDDEN =
      List.of(
          Cidr.of("0.0.0.0", 8),
          Cidr.of("10.0.0.0", 8),
          Cidr.of("100.64.0.0", 10),
          Cidr.of("127.0.0.0", 8),
          Cidr.of("169.254.0.0", 16),
          Cidr.of("172.16.0.0", 12),
          Cidr.of("192.0.0.0", 24),
          Cidr.of("192.0.2.0", 24),
          Cidr.of("192.168.0.0", 16),
          Cidr.of("198.18.0.0", 15),
          Cidr.of("198.51.100.0", 24),
          Cidr.of("203.0.113.0", 24),
          Cidr.of("224.0.0.0", 3),
          Cidr.of("::", 127),
          Cidr.of("64:ff9b::", 96),
          Cidr.of("2001:db8::", 32),
          Cidr.of("fc00::", 7),
          Cidr.of("fe80::", 10),
          Cidr.of("ff00::", 8));

  /** Whether {@code address} is one an IdP call may never dial. */
  public static boolean isForbidden(final InetAddress address) {
    final var bytes = address.getAddress();
    return FORBIDDEN.stream().anyMatch(range -> range.contains(bytes));
  }

  /** A resolver that answers only when every address of the host is public (or allow-listed). */
  public static DnsResolver publicOnly(final Resolver resolver, final Set<String> allowedHosts) {
    return new DnsResolver() {
      @Override
      public InetAddress[] resolve(final String host) throws UnknownHostException {
        final var addresses = resolver.resolve(host);

        if (!allowedHosts.contains(host.toLowerCase(Locale.ROOT))) {
          for (final var address : addresses) {
            if (isForbidden(address)) {
              throw new UnknownHostException(host + " resolves to a non-public address");
            }
          }
        }

        return addresses;
      }

      @Override
      public String resolveCanonicalHostname(final String host) {
        return host;
      }
    };
  }

  /** An address prefix: the first {@code bits} bits of {@code prefix}. */
  private record Cidr(byte[] prefix, int bits) {

    static Cidr of(final String literal, final int bits) {
      try {
        // A literal address: no name is looked up.
        return new Cidr(InetAddress.getByName(literal).getAddress(), bits);
      } catch (final UnknownHostException e) {
        throw new IllegalArgumentException(literal, e);
      }
    }

    boolean contains(final byte[] address) {
      if (address.length != this.prefix.length) {
        return false;
      }

      final var whole = this.bits / Byte.SIZE;

      for (var i = 0; i < whole; i++) {
        if (address[i] != this.prefix[i]) {
          return false;
        }
      }

      final var rest = this.bits % Byte.SIZE;
      final var mask = (0xff << (Byte.SIZE - rest)) & 0xff;

      return rest == 0 || (address[whole] & mask) == (this.prefix[whole] & mask);
    }
  }
}
