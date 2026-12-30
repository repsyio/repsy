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
package io.repsy.protocols.docker.shared.proxy;

import static io.repsy.protocols.oci.utils.OciMediaTypeUtils.OCI_IMAGE_INDEX;
import static io.repsy.protocols.oci.utils.OciMediaTypeUtils.OCI_MANIFEST_SCHEMA1;

import io.repsy.libs.proxy.upstream.DigestMismatchException;
import io.repsy.protocols.docker.shared.tag.dtos.ManifestDetails;
import io.repsy.protocols.oci.utils.OciDigestUtils;
import io.repsy.protocols.shared.utils.BlobDigests;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.regex.Pattern;
import lombok.experimental.UtilityClass;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Reads the manifest of an upstream (RPS-2991). It is served byte for byte as the upstream wrote
 * it, an index included: the client picks the platform, and every digest stays valid.
 */
@UtilityClass
public class DockerProxyManifestUtils {

  private static final int SCHEMA_VERSION = 2;

  private static final Pattern REFERRERS_TAG =
      Pattern.compile("sha256-[0-9a-f]{64}|sha512-[0-9a-f]{128}");

  /**
   * Whether it is the tag of the OCI referrers tag schema, {@code sha256-<digest>}: the list of
   * what is attached to an image. A client asks for it during a pull and takes 404 as "nothing",
   * but gives the pull up on any other failure (RPS-3000).
   */
  public static boolean isReferrersTag(final String reference) {
    return REFERRERS_TAG.matcher(reference).matches();
  }

  /**
   * The manifest as it is served.
   *
   * @param reference The tag or digest it was asked for by
   * @throws DigestMismatchException when the reference is a digest the body does not have
   * @throws IOException when the body is not a manifest, as the page of a captive portal
   */
  public static ManifestDetails read(
      final ObjectMapper objectMapper, final String reference, final String body)
      throws IOException {

    final var bytes = body.getBytes(StandardCharsets.UTF_8);

    if (BlobDigests.isSupported(reference)
        && !BlobDigests.matches(reference, new ByteArrayInputStream(bytes))) {
      throw new DigestMismatchException(reference);
    }

    final var canonical = OciDigestUtils.SHA256_PREFIX + BlobDigests.sha256Hex(bytes);

    return new ManifestDetails(
        mediaTypeOf(parse(objectMapper, body)),
        OciDigestUtils.reportedDigest(reference, canonical),
        body);
  }

  private static JsonNode parse(final ObjectMapper objectMapper, final String body)
      throws IOException {

    final JsonNode manifest;

    try {
      manifest = objectMapper.readTree(body);
    } catch (final JacksonException e) {
      throw new IOException("The upstream did not answer a manifest", e);
    }

    if (manifest.path("schemaVersion").asInt(0) != SCHEMA_VERSION) {
      throw new IOException("The upstream did not answer a manifest of schema version 2");
    }

    return manifest;
  }

  /** Only an OCI manifest may leave its media type out. */
  private static String mediaTypeOf(final JsonNode manifest) {

    final var mediaType = manifest.path("mediaType").asString("");

    if (!mediaType.isEmpty()) {
      return mediaType;
    }

    return manifest.path("manifests").isArray() ? OCI_IMAGE_INDEX : OCI_MANIFEST_SCHEMA1;
  }
}
