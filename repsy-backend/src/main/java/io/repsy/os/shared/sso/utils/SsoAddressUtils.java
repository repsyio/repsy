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

  /**
   * Loopback, private, link-local, shared, reserved, documentation and multicast ranges. They are
   * written as bytes, not as address literals: no address here is ever dialled.
   */
  private static final List<Cidr> FORBIDDEN =
      List.of(
          Cidr.v4(0, 0, 0, 0, 8),
          Cidr.v4(10, 0, 0, 0, 8),
          Cidr.v4(100, 64, 0, 0, 10),
          Cidr.v4(127, 0, 0, 0, 8),
          Cidr.v4(169, 254, 0, 0, 16),
          Cidr.v4(172, 16, 0, 0, 12),
          Cidr.v4(192, 0, 0, 0, 24),
          Cidr.v4(192, 0, 2, 0, 24),
          Cidr.v4(192, 168, 0, 0, 16),
          Cidr.v4(198, 18, 0, 0, 15),
          Cidr.v4(198, 51, 100, 0, 24),
          Cidr.v4(203, 0, 113, 0, 24),
          Cidr.v4(224, 0, 0, 0, 3),
          Cidr.v6(127),
          Cidr.v6(96, 0x64, 0xff9b),
          Cidr.v6(32, 0x2001, 0xdb8),
          Cidr.v6(7, 0xfc00),
          Cidr.v6(10, 0xfe80),
          Cidr.v6(8, 0xff00));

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
  private static final class Cidr {

    private static final int IPV6_BYTES = 16;

    private final byte[] prefix;
    private final int bits;

    private Cidr(final byte[] prefix, final int bits) {
      this.prefix = prefix;
      this.bits = bits;
    }

    /** An IPv4 prefix of the four octets {@code a.b.c.d}. */
    static Cidr v4(final int a, final int b, final int c, final int d, final int bits) {
      return new Cidr(new byte[] {(byte) a, (byte) b, (byte) c, (byte) d}, bits);
    }

    /** An IPv6 prefix whose leading 16-bit groups are {@code groups}, the rest zero. */
    static Cidr v6(final int bits, final int... groups) {
      final var bytes = new byte[IPV6_BYTES];
      for (var i = 0; i < groups.length; i++) {
        bytes[2 * i] = (byte) (groups[i] >> Byte.SIZE);
        bytes[2 * i + 1] = (byte) groups[i];
      }
      return new Cidr(bytes, bits);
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
