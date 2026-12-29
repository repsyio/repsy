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

import io.repsy.protocols.ruby.shared.proxy.RubyVersionsIndex.Digests;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;
import org.apache.commons.codec.digest.DigestUtils;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.AbstractResource;
import org.springframework.core.io.InputStreamResource;
import org.springframework.core.io.Resource;

/**
 * Joins the {@code /versions} files of the upstreams with the gems of the repository.
 *
 * @param localNames The gems the repository holds; an upstream gem of the same name is left out
 * @param localLines Their lines in {@code /versions}, each with its line feed
 */
public record RubyVersionsMerger(Set<String> localNames, String localLines) {

  private static final String HEADER_END = "---\n";

  /**
   * Joins the gems of one repository.
   *
   * @param localNames The gems the repository holds
   * @param localIndex Its own {@code /versions} file; the header, which has the current time, is
   *     not used
   */
  public static RubyVersionsMerger of(final List<String> localNames, final String localIndex) {

    final var header = localIndex.indexOf(HEADER_END);

    return new RubyVersionsMerger(
        Set.copyOf(localNames),
        header < 0 ? localIndex : localIndex.substring(header + HEADER_END.length()));
  }

  /**
   * The joined file of files that can be read again. It is read once to know its digests, so a
   * client can ask whether it changed and for its end only.
   *
   * @param files The files of the upstreams, first wins, not empty
   */
  @SuppressWarnings("java:S4790") // Bundler before 2.5 compares the ETag with the MD5 of the body
  public RubyVersionsIndex merge(final List<Resource> files) throws IOException {

    final var md5 = DigestUtils.getMd5Digest();
    final var sha256 = DigestUtils.getSha256Digest();
    final long length;

    try (var content = this.open(files)) {
      length =
          content.transferTo(
              new OutputStream() {
                @Override
                public void write(final int single) {
                  md5.update((byte) single);
                  sha256.update((byte) single);
                }

                @Override
                public void write(final byte[] buffer, final int offset, final int count) {
                  md5.update(buffer, offset, count);
                  sha256.update(buffer, offset, count);
                }
              });
    }

    return new RubyVersionsIndex(
        new MergedResource(this, files, length),
        new Digests(
            HexFormat.of().formatHex(md5.digest()),
            Base64.getEncoder().encodeToString(sha256.digest())));
  }

  /**
   * The joined file of files of which one is still arriving; it can be read once.
   *
   * @param files The files of the upstreams, first wins, not empty; closed with the content
   */
  public RubyVersionsIndex mergeWhileRead(final List<Resource> files) throws IOException {
    return new RubyVersionsIndex(new InputStreamResource(this.open(files)), null);
  }

  private InputStream open(final List<Resource> files) throws IOException {

    final var streams = new ArrayList<InputStream>();

    try {
      for (final var file : files) {
        streams.add(file.getInputStream());
      }

      return new RubyVersionsInputStream(streams, this.localNames, this.localLines);
    } catch (final IOException e) {
      RubyVersionsInputStream.closeAll(streams);
      throw e;
    }
  }

  private static final class MergedResource extends AbstractResource {

    private final RubyVersionsMerger merger;
    private final List<Resource> files;
    private final long length;

    private MergedResource(
        final RubyVersionsMerger merger, final List<Resource> files, final long length) {
      this.merger = merger;
      this.files = files;
      this.length = length;
    }

    @Override
    public InputStream getInputStream() throws IOException {
      return this.merger.open(this.files);
    }

    @Override
    public long contentLength() {
      return this.length;
    }

    @Override
    public String getDescription() {
      return "the versions of a proxy repository";
    }

    @Override
    public boolean equals(final @Nullable Object other) {
      return this == other;
    }

    @Override
    public int hashCode() {
      return System.identityHashCode(this);
    }
  }
}
