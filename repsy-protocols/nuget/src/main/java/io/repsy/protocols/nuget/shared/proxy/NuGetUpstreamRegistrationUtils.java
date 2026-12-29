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
package io.repsy.protocols.nuget.shared.proxy;

import io.repsy.protocols.nuget.shared.utils.NuGetRegistrationPageUtils;
import io.repsy.protocols.nuget.shared.utils.NuGetUrlBuilder;
import io.repsy.protocols.nuget.shared.utils.NuGetVersionUtils;
import java.util.Optional;
import java.util.stream.StreamSupport;
import lombok.experimental.UtilityClass;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Turns the registration of an upstream into that of this repository: every link names the
 * repository, everything else stays, such as deprecations and known vulnerabilities.
 */
@UtilityClass
public class NuGetUpstreamRegistrationUtils {

  private static final String ID = "@id";
  private static final String ITEMS = "items";
  private static final String CATALOG_ENTRY = "catalogEntry";
  private static final String PACKAGE_CONTENT = "packageContent";
  private static final String REGISTRATION = "registration";
  private static final String VERSION = "version";
  private static final String INDEX = "index";

  /** Whether the index has the versions of the page in it, so there is no document of its own. */
  public static boolean isInline(final JsonNode page) {
    return page.path(ITEMS).isArray();
  }

  /** The pages of an index, in its order. */
  public static JsonNode pagesOf(final JsonNode index) {
    return index.path(ITEMS);
  }

  /** The address of a page at the upstream, empty when it has none. */
  public static String addressOf(final JsonNode page) {
    return page.path(ID).asString("");
  }

  /** Whether a version is between the first and the last one of a page. */
  public static boolean mayHold(final JsonNode page, final String version) {

    return compare(page.path("lower"), version) <= 0 && compare(page.path("upper"), version) >= 0;
  }

  /** A page without the limit may hold every version. */
  private static int compare(final JsonNode limit, final String version) {

    return limit.isString()
        ? NuGetVersionUtils.VERSION_COMPARATOR.compare(limit.asString(), version)
        : 0;
  }

  /**
   * The index of this repository. Pages that are not in it are named by their number.
   *
   * @param index The index of the upstream, left as it is
   * @param packageId The id in lower case
   */
  public static ObjectNode toIndex(
      final ObjectNode index, final String packageId, final String baseUrl) {

    final var links = new Links(baseUrl, packageId);
    final var served = index.deepCopy();
    var number = 0;

    served.put(ID, links.index());

    for (final var page : pagesOf(served)) {
      if (page instanceof final ObjectNode node) {
        rewritePage(node, number, links);
      }

      number++;
    }

    return served;
  }

  /**
   * A page of this repository.
   *
   * @param page The page of the upstream, left as it is
   * @param number Its number in the index
   * @param packageId The id in lower case
   */
  public static ObjectNode toPage(
      final ObjectNode page, final int number, final String packageId, final String baseUrl) {

    final var served = page.deepCopy();

    rewritePage(served, number, new Links(baseUrl, packageId));

    return served;
  }

  /**
   * The leaf of a version, like the repository answers its own: with the catalog entry in it.
   *
   * @param page The page of the upstream
   * @param file The version
   * @return empty when the page does not have the version
   */
  public static Optional<ObjectNode> toLeaf(
      final JsonNode page, final NuGetPackageFile file, final String baseUrl) {

    return StreamSupport.stream(page.path(ITEMS).spliterator(), false)
        .filter(item -> file.version().equals(versionOf(item)))
        .findFirst()
        .map(item -> toLeaf((ObjectNode) item, new Links(baseUrl, file.packageId())));
  }

  private static ObjectNode toLeaf(final ObjectNode item, final Links links) {

    final var leaf = item.deepCopy();
    final var entry = leaf.path(CATALOG_ENTRY);

    rewriteItem(leaf, links);
    leaf.putPOJO("@context", NuGetRegistrationPageUtils.NUGET_CONTEXT);
    leaf.putIfAbsent("listed", entry.get("listed"));
    leaf.putIfAbsent("published", entry.get("published"));

    return leaf;
  }

  private static void rewritePage(final ObjectNode page, final int number, final Links links) {

    page.put(ID, links.page(number));
    page.put("parent", links.index());

    for (final var item : page.path(ITEMS)) {
      if (item instanceof final ObjectNode node) {
        rewriteItem(node, links);
      }
    }
  }

  private static void rewriteItem(final ObjectNode item, final Links links) {

    final var version = versionOf(item);
    final var leaf = links.leaf(version);

    item.put(ID, leaf);
    item.put(PACKAGE_CONTENT, links.nupkg(version));
    item.put(REGISTRATION, links.index());

    if (item.path(CATALOG_ENTRY) instanceof final ObjectNode entry) {
      dropLinks(entry, links);
      entry.put(ID, leaf);
      entry.put(PACKAGE_CONTENT, links.nupkg(version));
    }
  }

  private static String versionOf(final JsonNode item) {

    final var version = item.path(CATALOG_ENTRY).path(VERSION).asString("");

    return NuGetUpstreamNames.normalizeVersion(version).orElse("");
  }

  /** What is in a catalog entry has an address in the catalog of the upstream; it is not needed. */
  private static void dropLinks(final JsonNode node, final Links links) {

    if (node instanceof final ObjectNode object) {
      object.remove(ID);

      if (object.has(REGISTRATION)) {
        object.put(REGISTRATION, links.indexOf(object.path("id").asString("")));
      }
    }

    node.forEach(child -> dropLinks(child, links));
  }

  /** The addresses of a package in this repository. */
  private record Links(String baseUrl, String packageId) {

    String index() {
      return this.indexOf(this.packageId);
    }

    /** The registration of another package, such as a dependency. */
    String indexOf(final String otherId) {

      final var id = NuGetUpstreamNames.normalizeId(otherId).orElse(this.packageId);

      return NuGetUrlBuilder.leafUrl(NuGetUrlBuilder.registrationBase(this.baseUrl, id), INDEX);
    }

    String page(final int number) {
      return this.leaf("page/" + number);
    }

    String leaf(final String version) {

      return NuGetUrlBuilder.leafUrl(
          NuGetUrlBuilder.registrationBase(this.baseUrl, this.packageId), version);
    }

    String nupkg(final String version) {

      return NuGetUrlBuilder.nupkgUrl(
          NuGetUrlBuilder.packageBase(this.baseUrl, this.packageId), this.packageId, version);
    }
  }
}
