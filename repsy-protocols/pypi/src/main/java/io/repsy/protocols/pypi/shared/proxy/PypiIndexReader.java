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
package io.repsy.protocols.pypi.shared.proxy;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import lombok.RequiredArgsConstructor;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;

/** Reads the index of a project, as JSON (PEP 691) or as HTML (PEP 503). */
@RequiredArgsConstructor
class PypiIndexReader {

  private static final Pattern FILENAME = Pattern.compile("\\w[\\w.+!~-]*");

  /** What pip installs; any other link of a page is not a distribution. */
  private static final List<String> EXTENSIONS =
      List.of(".whl", ".tar.gz", ".zip", ".tar.bz2", ".tar.xz", ".tgz", ".tbz", ".tar", ".egg");

  private static final List<String> METADATA_KEYS =
      List.of("core-metadata", "data-dist-info-metadata", "dist-info-metadata");
  private static final List<String> METADATA_ATTRIBUTES =
      List.of("data-core-metadata", "data-dist-info-metadata");

  private final ObjectMapper objectMapper;

  /**
   * @param content The document; its first character tells which of the two it is, because an
   *     upstream may ignore what it was asked for
   * @param page Its address, which relative links are resolved against
   */
  List<PypiIndexFile> read(final InputStream content, final URI page) throws IOException {

    final var buffered = new BufferedInputStream(content);

    return (isJson(buffered) ? this.readJson(buffered, page) : readHtml(buffered, page))
        .filter(file -> isDistribution(file.filename()))
        .toList();
  }

  private static boolean isJson(final InputStream content) throws IOException {

    content.mark(1);
    final var first = content.read();
    content.reset();

    return first == '{';
  }

  private Stream<PypiIndexFile> readJson(final InputStream content, final URI page)
      throws IOException {

    try {
      return this.objectMapper.readValue(content, Map.class).get("files")
              instanceof final List<?> files
          ? files.stream()
              .filter(Map.class::isInstance)
              .flatMap(file -> ofJson((Map<?, ?>) file, page).stream())
          : Stream.empty();
    } catch (final JacksonException e) {
      throw new IOException("The upstream did not answer with an index", e);
    }
  }

  private static Optional<PypiIndexFile> ofJson(final Map<?, ?> file, final URI page) {

    final var hashes = file.get("hashes") instanceof final Map<?, ?> map ? map : Map.of();

    return resolve(page, textOf(file.get("url")))
        .map(
            uri ->
                new PypiIndexFile(
                    textOf(file.get("filename")),
                    withoutFragment(uri),
                    PypiHashUtils.digestOf(hashes).orElse(null),
                    file.get("requires-python") instanceof final String versions ? versions : null,
                    yankedOf(file.get("yanked")),
                    metadataOf(file),
                    file.get("size") instanceof final Number size ? size.longValue() : null));
  }

  private static String textOf(final @Nullable Object value) {
    return value instanceof final String text ? text : "";
  }

  private static @Nullable String yankedOf(final @Nullable Object value) {

    if (value instanceof final String reason) {
      return reason;
    }

    return Boolean.TRUE.equals(value) ? "" : null;
  }

  private static @Nullable String metadataOf(final Map<?, ?> file) {

    final var value =
        METADATA_KEYS.stream()
            .<Object>map(file::get)
            .filter(Objects::nonNull)
            .findFirst()
            .orElse(false);

    if (value instanceof final Map<?, ?> hashes) {
      return PypiHashUtils.digestOf(hashes).orElse("");
    }

    return Boolean.TRUE.equals(value) ? "" : null;
  }

  private static Stream<PypiIndexFile> readHtml(final InputStream content, final URI page)
      throws IOException {

    return Jsoup.parse(content, null, page.toString()).select("a[href]").stream()
        .flatMap(link -> ofLink(link, page).stream());
  }

  private static Optional<PypiIndexFile> ofLink(final Element link, final URI page) {

    return resolve(page, link.absUrl("href"))
        .map(
            uri ->
                new PypiIndexFile(
                    filenameOf(uri),
                    withoutFragment(uri),
                    PypiHashUtils.digestOf(Objects.requireNonNullElse(uri.getFragment(), ""))
                        .orElse(null),
                    attributeOf(link, "data-requires-python"),
                    attributeOf(link, "data-yanked"),
                    metadataOf(link),
                    null));
  }

  private static String filenameOf(final URI uri) {

    final var path = Objects.requireNonNullElse(uri.getPath(), "");

    return path.substring(path.lastIndexOf('/') + 1);
  }

  private static @Nullable String attributeOf(final Element link, final String name) {
    return link.hasAttr(name) ? link.attr(name) : null;
  }

  private static @Nullable String metadataOf(final Element link) {

    return METADATA_ATTRIBUTES.stream()
        .filter(link::hasAttr)
        .findFirst()
        .map(link::attr)
        .filter(value -> !"false".equals(value))
        .map(value -> PypiHashUtils.digestOf(value).orElse(""))
        .orElse(null);
  }

  /** Empty for a link that is no web address, which belongs to no file. */
  private static Optional<URI> resolve(final URI page, final String url) {

    try {
      return Optional.of(page.resolve(url))
          .filter(uri -> "https".equals(uri.getScheme()) || "http".equals(uri.getScheme()));
    } catch (final IllegalArgumentException _) {
      return Optional.empty();
    }
  }

  private static String withoutFragment(final URI uri) {

    final var url = uri.toString();
    final var fragment = url.indexOf('#');

    return fragment < 0 ? url : url.substring(0, fragment);
  }

  private static boolean isDistribution(final String filename) {

    final var lowerCase = filename.toLowerCase(Locale.ROOT);

    return FILENAME.matcher(filename).matches()
        && EXTENSIONS.stream().anyMatch(lowerCase::endsWith);
  }
}
