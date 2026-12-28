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

import io.repsy.core.error_handling.exceptions.BadRequestException;
import java.net.InetAddress;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;

/**
 * SSRF guard for URLs the server will call on behalf of a user (proxy upstreams). A URL is accepted
 * when it is an absolute {@code http} or {@code https} URL without credentials whose host is not,
 * and does not resolve to, a private, loopback, link-local, multicast, carrier-grade NAT or
 * otherwise reserved address, which includes the cloud metadata services ({@code 169.254.169.254},
 * {@code fd00:ec2::254}, {@code 100.100.100.200}).
 *
 * <p>The host is judged the way a resolver would read it: IPv6 literals, IPv4-mapped and NAT64 and
 * 6to4 IPv6 ranges (blocked as a whole), and the shorthand IPv4 forms (decimal {@code 2130706433},
 * hex {@code 0x7f.1}, octal {@code 0177.0.0.1}, {@code 127.1}) are all decoded before the check. A
 * DNS name is resolved and every address it returns must be allowed.
 *
 * <p>Limits: this is a check at the time of the call. It does not pin the resolved address for the
 * later connection, so DNS rebinding, and redirects to another host, are not covered by it.
 *
 * <p>The hosts given to the constructor skip the address check, not the check of the URL shape.
 *
 * <p>Failures are 400 with the {@code code} {@value #INVALID_URL} (not a usable URL) or {@value
 * #NOT_ALLOWED} (a forbidden target).
 */
public class OutboundUrlValidator {

  public static final String INVALID_URL = "invalidOutboundUrl";
  public static final String NOT_ALLOWED = "outboundUrlNotAllowed";

  private static final int MAX_URL_LENGTH = 2048;
  private static final int DEL = 0x7f;
  private static final long BYTE_MAX = 255;
  private static final int IPV4_BYTES = 4;
  private static final int HEX = 16;
  private static final int OCTAL = 8;

  /** The inet_aton forms: one to four parts, each decimal, 0x hex or leading-zero octal. */
  private static final Pattern NUMERIC_IPV4 =
      Pattern.compile("(?:0[xX][0-9a-fA-F]*|\\d+)(?:\\.(?:0[xX][0-9a-fA-F]*|\\d+)){0,3}");

  private static final List<String> RESERVED_SUFFIXES =
      List.of(".localhost", ".local", ".internal", ".localdomain");

  /**
   * Every address range a user must not make the server call. IPv4-mapped IPv6 addresses need no
   * entry: Java returns them as {@link java.net.Inet4Address}.
   */
  @SuppressWarnings("java:S1313") // the blocked ranges themselves, not addresses that are called
  private static final List<Cidr> BLOCKED =
      Stream.of(
              // IPv4: this network, private, carrier-grade NAT (also Alibaba metadata), loopback,
              // link local (the metadata services), IETF assignments, documentation, benchmarking
              // and everything from multicast up (reserved, broadcast)
              "0.0.0.0/8",
              "10.0.0.0/8",
              "100.64.0.0/10",
              "127.0.0.0/8",
              "169.254.0.0/16",
              "172.16.0.0/12",
              "192.0.0.0/24",
              "192.0.2.0/24",
              "192.168.0.0/16",
              "198.18.0.0/15",
              "198.51.100.0/24",
              "203.0.113.0/24",
              "224.0.0.0/3",
              // IPv6: ::/96 (unspecified, loopback and the IPv4-compatible form), NAT64, 6to4,
              // documentation, unique local (the AWS fd00:ec2::254 metadata), link local, site
              // local and multicast
              "::/96",
              "64:ff9b::/96",
              "2002::/16",
              "2001:db8::/32",
              "fc00::/7",
              "fe80::/10",
              "fec0::/10",
              "ff00::/8")
          .map(Cidr::parse)
          .toList();

  private final Function<String, InetAddress[]> resolver;
  private final Set<String> allowedHosts;

  /**
   * @param allowedHosts Host names or IP literals that skip the address check, so an upstream on
   *     the private network of the installation can be used
   */
  public OutboundUrlValidator(final Collection<String> allowedHosts) {
    this(OutboundUrlValidator::resolveAll, allowedHosts);
  }

  /** For tests: a resolver that does not touch the network. */
  OutboundUrlValidator(
      final Function<String, InetAddress[]> resolver, final Collection<String> allowedHosts) {

    this.resolver = resolver;
    this.allowedHosts =
        allowedHosts.stream()
            .map(host -> host.strip().toLowerCase(Locale.ROOT))
            .filter(host -> !host.isEmpty())
            .collect(Collectors.toUnmodifiableSet());
  }

  /**
   * Checks a URL.
   *
   * @param url The URL the server is about to store and later call
   * @throws BadRequestException {@code invalidOutboundUrl} or {@code outboundUrlNotAllowed}
   */
  public void validate(final String url) {

    requireUsableText(url);

    final var host = hostOf(parse(url));

    if (this.allowedHosts.contains(host.toLowerCase(Locale.ROOT))) {
      return;
    }

    for (final var address : this.addressesOf(host)) {
      if (isForbidden(address)) {
        throw new BadRequestException(NOT_ALLOWED);
      }
    }
  }

  private static void requireUsableText(final String url) {

    if (url.isBlank()
        || url.length() > MAX_URL_LENGTH
        || url.chars().anyMatch(c -> c <= ' ' || c == DEL)) {
      throw new BadRequestException(INVALID_URL);
    }
  }

  private static URI parse(final String url) {

    try {
      return new URI(url);
    } catch (final URISyntaxException _) {
      throw new BadRequestException(INVALID_URL);
    }
  }

  private static boolean isHttp(final @Nullable String scheme) {

    return scheme != null && (scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"));
  }

  private static String hostOf(final URI uri) {

    if (!isHttp(uri.getScheme()) || uri.getRawAuthority() == null || uri.getRawUserInfo() != null) {
      throw new BadRequestException(INVALID_URL);
    }

    final var host = uri.getHost();

    if (host == null || host.isBlank()) {
      throw new BadRequestException(INVALID_URL);
    }

    return host;
  }

  private InetAddress[] addressesOf(final String rawHost) {

    final var host =
        rawHost.startsWith("[") && rawHost.endsWith("]")
            ? rawHost.substring(1, rawHost.length() - 1)
            : rawHost;

    if (host.contains("%")) {
      throw new BadRequestException(INVALID_URL);
    }

    if (host.contains(":")) {
      return new InetAddress[] {literal(host)};
    }

    return this.addressesOfName(stripTrailingDots(host).toLowerCase(Locale.ROOT));
  }

  private static String stripTrailingDots(final String host) {

    var result = host;

    while (result.endsWith(".")) {
      result = result.substring(0, result.length() - 1);
    }

    return result;
  }

  private static boolean isReservedName(final String name) {

    return name.equals("localhost") || RESERVED_SUFFIXES.stream().anyMatch(name::endsWith);
  }

  private InetAddress[] addressesOfName(final String name) {

    if (name.isEmpty()) {
      throw new BadRequestException(INVALID_URL);
    }

    if (NUMERIC_IPV4.matcher(name).matches()) {
      return new InetAddress[] {parseNumericIpv4(name)};
    }

    if (isReservedName(name)) {
      throw new BadRequestException(NOT_ALLOWED);
    }

    try {
      return this.resolver.apply(name);
    } catch (final RuntimeException _) {
      // A name that does not resolve (yet) has no address that could be private, and the e2e and
      // docs use .invalid hosts on purpose; the fetch simply fails later. Names that do resolve
      // are checked address by address.
      return new InetAddress[0];
    }
  }

  private static InetAddress[] resolveAll(final String host) {

    try {
      return InetAddress.getAllByName(host);
    } catch (final UnknownHostException e) {
      throw new IllegalArgumentException(e);
    }
  }

  private static InetAddress literal(final String ipv6) {

    try {
      // A string that holds a colon is never looked up in DNS by getByName.
      return InetAddress.getByName(ipv6);
    } catch (final UnknownHostException _) {
      throw new BadRequestException(INVALID_URL);
    }
  }

  /** Decodes the inet_aton shorthand: the last part fills every byte that is not named before. */
  private static InetAddress parseNumericIpv4(final String host) {

    final var values =
        Arrays.stream(host.split("\\.", -1)).mapToLong(OutboundUrlValidator::parsePart).toArray();

    return toAddress(combine(values));
  }

  private static long combine(final long[] values) {

    final var last = values.length - 1;
    long address = 0;

    for (int i = 0; i < last; i++) {
      requireAtMost(values[i], BYTE_MAX);
      address |= values[i] << (Byte.SIZE * (IPV4_BYTES - 1 - i));
    }

    final var limit = 1L << (Byte.SIZE * (IPV4_BYTES - last));

    requireAtMost(values[last], limit - 1);

    return address | values[last];
  }

  private static void requireAtMost(final long value, final long max) {

    if (value > max) {
      throw new BadRequestException(INVALID_URL);
    }
  }

  private static InetAddress toAddress(final long address) {

    final var bytes = new byte[IPV4_BYTES];

    for (int i = 0; i < IPV4_BYTES; i++) {
      bytes[i] = (byte) (address >> (Byte.SIZE * (IPV4_BYTES - 1 - i)));
    }

    try {
      return InetAddress.getByAddress(bytes);
    } catch (final UnknownHostException _) {
      throw new BadRequestException(INVALID_URL);
    }
  }

  private static long parsePart(final String part) {

    try {
      if (part.startsWith("0x")) {
        return part.length() == 2 ? 0 : Long.parseLong(part.substring(2), HEX);
      }

      if (part.length() > 1 && part.startsWith("0")) {
        return Long.parseLong(part.substring(1), OCTAL);
      }

      return Long.parseLong(part);
    } catch (final NumberFormatException _) {
      throw new BadRequestException(INVALID_URL);
    }
  }

  public static boolean isForbidden(final InetAddress address) {

    final var bytes = address.getAddress();

    return BLOCKED.stream().anyMatch(range -> range.contains(bytes));
  }

  /** An address prefix: the first {@code bits} bits of {@code prefix}. */
  private static final class Cidr {

    private final byte[] prefix;
    private final int bits;

    private Cidr(final byte[] prefix, final int bits) {
      this.prefix = prefix;
      this.bits = bits;
    }

    static Cidr parse(final String cidr) {

      final var slash = cidr.indexOf('/');

      try {
        return new Cidr(
            InetAddress.getByName(cidr.substring(0, slash)).getAddress(),
            Integer.parseInt(cidr.substring(slash + 1)));
      } catch (final UnknownHostException e) {
        throw new IllegalStateException(e);
      }
    }

    boolean contains(final byte[] address) {

      if (address.length != this.prefix.length) {
        return false;
      }

      final var whole = this.bits / Byte.SIZE;
      final var rest = this.bits % Byte.SIZE;

      if (!Arrays.equals(address, 0, whole, this.prefix, 0, whole)) {
        return false;
      }

      if (rest == 0) {
        return true;
      }

      final var mask = (byte) (-1 << (Byte.SIZE - rest));

      return (address[whole] & mask) == (this.prefix[whole] & mask);
    }
  }
}
