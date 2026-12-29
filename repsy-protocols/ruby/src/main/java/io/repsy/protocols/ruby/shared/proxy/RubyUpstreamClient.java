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
package io.repsy.protocols.ruby.shared.proxy;

import io.repsy.libs.proxy.upstream.DigestCheckingInputStream;
import io.repsy.libs.proxy.upstream.LengthCheckingInputStream;
import io.repsy.libs.proxy.upstream.LimitedInputStream;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.libs.proxy.upstream.UpstreamClient;
import io.repsy.libs.proxy.upstream.UpstreamFile;
import io.repsy.libs.proxy.upstream.UpstreamUnavailableException;
import io.repsy.libs.proxy.upstream.UpstreamUrlUtils;
import io.repsy.protocols.shared.storage.EncryptedTempFile;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.zip.InflaterInputStream;
import lombok.RequiredArgsConstructor;
import org.apache.commons.codec.digest.DigestUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.Resource;

/** Reads gems from the upstream RubyGems registries (compact index) of a proxy repository. */
@RequiredArgsConstructor
public class RubyUpstreamClient {

  private static final Map<String, String> INDEX_HEADERS = Map.of("Accept-Encoding", "gzip");
  private static final String VERSIONS = "versions";

  /** A compact index file has a header, which ends with {@code ---} and may have a date. */
  private static final List<String> INDEX_STARTS = List.of("---", "created_at:");

  private static final int INDEX_START_LENGTH = 16;

  /** The version of the Marshal format, the first two bytes of every gemspec. */
  private static final byte[] MARSHAL_VERSION = {4, 8};

  /** Far above every real gemspec: a small answer must not inflate to fill the memory. */
  private static final int MAX_GEMSPEC_SIZE = 10 * 1024 * 1024;

  /** The largest one seen on rubygems.org, that of {@code aws-sdk-resources}, has 2.6 MB. */
  private static final long MAX_INFO_SIZE = 16L * 1024 * 1024;

  private final UpstreamClient upstreamClient;

  /**
   * The {@code /info} file of a gem, of the first upstream that has it.
   *
   * @param upstreams The upstreams, first is asked first
   * @return empty when no upstream has the gem
   * @throws UpstreamUnavailableException when none had it and at least one could not be asked
   */
  public Optional<RubyUpstreamInfo> fetchInfo(final List<Upstream> upstreams, final String gemName)
      throws UpstreamUnavailableException {

    return UpstreamClient.firstAnswer(
        upstreams, gemName, upstream -> this.fetchInfo(upstream, gemName));
  }

  private Optional<RubyUpstreamInfo> fetchInfo(final Upstream upstream, final String gemName)
      throws IOException {

    final var file =
        this.upstreamClient.fetch(upstream, uriOf(upstream, "info/" + gemName), INDEX_HEADERS);

    if (file.isEmpty()) {
      return Optional.empty();
    }

    try (var content = new LimitedInputStream(openIndex(file.get()), MAX_INFO_SIZE)) {
      return Optional.of(
          new RubyUpstreamInfo(
              gemName, upstream.url(), new String(content.readAllBytes(), StandardCharsets.UTF_8)));
    }
  }

  /**
   * The {@code .gem} of a version, streamed and checked against its checksum on the way.
   *
   * @param upstreams The upstreams, one of which the index is of
   * @return empty when there is no such file
   * @throws UpstreamUnavailableException when the upstream could not be asked
   */
  public Optional<RubyUpstreamFile> fetchGem(
      final List<Upstream> upstreams, final RubyUpstreamGem gem)
      throws UpstreamUnavailableException {

    return this.fetchFile(upstreams, gem, "gems/" + gem.fullName() + ".gem")
        .map(file -> check(file, gem.digest()));
  }

  private static RubyUpstreamFile check(final UpstreamFile file, final @Nullable String digest) {

    return digest == null
        ? new RubyUpstreamFile(file.content(), file.length(), false)
        : new RubyUpstreamFile(
            new DigestCheckingInputStream(file.content(), digest, file.length()),
            file.length(),
            true);
  }

  /**
   * The gemspec of a version, which {@code gem install} reads before it fetches the gem. The index
   * has no checksum for it; its compressed form has one, so it is known to be complete.
   *
   * @param upstreams The upstreams, one of which the index is of
   * @return The Marshal bytes, not compressed; empty when there is no such file
   * @throws UpstreamUnavailableException when the upstream could not be asked or sent something
   *     else
   */
  public Optional<byte[]> fetchGemspec(final List<Upstream> upstreams, final RubyUpstreamGem gem)
      throws UpstreamUnavailableException {

    final var file =
        this.fetchFile(upstreams, gem, "quick/Marshal.4.8/" + gem.fullName() + ".gemspec.rz");

    if (file.isEmpty()) {
      return Optional.empty();
    }

    try (var content = new InflaterInputStream(file.get().content())) {
      final var gemspec = content.readNBytes(MAX_GEMSPEC_SIZE + 1);

      if (gemspec.length > MAX_GEMSPEC_SIZE || !startsWithMarshalVersion(gemspec)) {
        throw new IOException("The upstream did not answer with a gemspec");
      }

      return Optional.of(gemspec);
    } catch (final IOException e) {
      throw new UpstreamUnavailableException("The gemspec could not be read", e);
    }
  }

  private static boolean startsWithMarshalVersion(final byte[] gemspec) {
    return gemspec.length > MARSHAL_VERSION.length
        && gemspec[0] == MARSHAL_VERSION[0]
        && gemspec[1] == MARSHAL_VERSION[1];
  }

  private Optional<UpstreamFile> fetchFile(
      final List<Upstream> upstreams, final RubyUpstreamGem gem, final String path)
      throws UpstreamUnavailableException {

    final var owner =
        upstreams.stream().filter(upstream -> upstream.url().equals(gem.upstreamUrl())).toList();

    return UpstreamClient.firstAnswer(
        owner,
        path,
        upstream -> this.upstreamClient.fetch(upstream, uriOf(upstream, path), Map.of()));
  }

  /**
   * The {@code /versions} file of one upstream, while it arrives.
   *
   * @return The body, to be closed by the caller; empty when the upstream has no compact index
   * @throws IOException when the upstream could not be asked or answered with something else
   */
  public Optional<InputStream> fetchVersions(final Upstream upstream) throws IOException {

    final var file = this.upstreamClient.fetch(upstream, uriOf(upstream, VERSIONS), INDEX_HEADERS);

    return file.isEmpty() ? Optional.empty() : Optional.of(openIndex(file.get()));
  }

  /**
   * Brings a copy of the {@code /versions} file up to date with the end of the one of the upstream,
   * which appends to it. The last byte of the copy is asked for again, as a range must not be
   * empty.
   *
   * @param copy What the upstream had, readable again
   * @return The file as it is now, to be closed by the caller; empty when only the whole file can
   *     tell, because the upstream rewrote it, or knows no ranges or no digest
   * @throws IOException when the upstream could not be asked
   */
  public Optional<EncryptedTempFile> fetchUpdatedVersions(
      final Upstream upstream, final Resource copy) throws IOException {

    final var length = copy.contentLength();

    if (length < 1) {
      return Optional.empty();
    }

    final var tail = this.upstreamClient.fetchTail(upstream, uriOf(upstream, VERSIONS), length - 1);

    if (tail.isEmpty()) {
      return Optional.empty();
    }

    final var file = tail.get().file();

    try (var content = new LengthCheckingInputStream(file.content(), file.length())) {
      return tail.get().partial() && tail.get().sha256() != null
          ? append(copy, content, tail.get().sha256())
          : Optional.empty();
    }
  }

  private static Optional<EncryptedTempFile> append(
      final Resource copy, final InputStream tail, final String sha256) throws IOException {

    final var file = EncryptedTempFile.create(null, "repsy-proxy-");

    try {
      final var digest = DigestUtils.getSha256Digest();

      try (var out = new DigestOutputStream(file.openOutputStream(), digest);
          var start = copy.getInputStream()) {
        start.transferTo(out);
        tail.skipNBytes(1);
        tail.transferTo(out);
      }

      if (Base64.getEncoder().encodeToString(digest.digest()).equals(sha256)) {
        return Optional.of(file);
      }
    } catch (final IOException e) {
      file.close();
      throw e;
    }

    file.close();
    return Optional.empty();
  }

  private static URI uriOf(final Upstream upstream, final String path) throws IOException {

    try {
      return UpstreamClient.uriOf(UpstreamUrlUtils.stripTrailingSlashes(upstream.url()), path);
    } catch (final IllegalArgumentException e) {
      throw new IOException("The upstream URL is not usable", e);
    }
  }

  /** Looks at the first bytes, so a login page is refused before anything of it was served. */
  private static InputStream openIndex(final UpstreamFile file) throws IOException {

    final var content =
        new BufferedInputStream(new LengthCheckingInputStream(file.content(), file.length()));

    try {
      content.mark(INDEX_START_LENGTH);
      final var start =
          new String(content.readNBytes(INDEX_START_LENGTH), StandardCharsets.ISO_8859_1);

      if (INDEX_STARTS.stream().noneMatch(start::startsWith)) {
        throw new IOException("The upstream did not answer with a compact index file");
      }

      content.reset();
    } catch (final IOException e) {
      content.close();
      throw e;
    }

    return content;
  }
}
