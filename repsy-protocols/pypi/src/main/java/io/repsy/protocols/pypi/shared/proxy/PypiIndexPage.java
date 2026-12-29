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

import java.nio.charset.StandardCharsets;
import java.util.List;
import lombok.experimental.UtilityClass;
import org.jspecify.annotations.Nullable;
import org.springframework.web.util.HtmlUtils;

/** Writes the index of an upstream project with links to this repository (PEP 503, PEP 658). */
@UtilityClass
public class PypiIndexPage {

  /**
   * @param packageName The normalized name
   * @param repoUri The address of the repository, without a slash at its end
   */
  public static byte[] render(
      final String packageName, final String repoUri, final List<PypiIndexFile> files) {

    final var title = "Links for " + HtmlUtils.htmlEscape(packageName);
    final var html =
        new StringBuilder("<!DOCTYPE html>\n<html lang=\"en\">\n<head><title>")
            .append(title)
            .append("</title></head>\n<body>\n<h1>")
            .append(title)
            .append("</h1>\n");
    final var base = repoUri + "/" + packageName + "/-/";

    files.forEach(file -> appendLink(html, base, file));

    return html.append("</body>\n</html>\n").toString().getBytes(StandardCharsets.UTF_8);
  }

  private static void appendLink(
      final StringBuilder html, final String base, final PypiIndexFile file) {

    final var digest = file.digest();
    final var fragment = digest == null ? "" : "#" + pairOf(digest);
    final var metadata = file.metadata();
    final var core = metadata != null && metadata.isEmpty() ? "true" : pairOf(metadata);

    html.append("<a");
    appendAttribute(html, "href", base + file.filename() + fragment);
    appendAttribute(html, "data-requires-python", file.requiresPython());
    appendAttribute(html, "data-yanked", file.yanked());
    appendAttribute(html, "data-dist-info-metadata", core);
    appendAttribute(html, "data-core-metadata", core);
    html.append('>').append(HtmlUtils.htmlEscape(file.filename())).append("</a><br/>\n");
  }

  private static @Nullable String pairOf(final @Nullable String digest) {
    return digest == null ? null : digest.replace(':', '=');
  }

  private static void appendAttribute(
      final StringBuilder html, final String name, final @Nullable String value) {

    if (value != null) {
      html.append(' ').append(name).append("=\"").append(HtmlUtils.htmlEscape(value)).append('"');
    }
  }
}
