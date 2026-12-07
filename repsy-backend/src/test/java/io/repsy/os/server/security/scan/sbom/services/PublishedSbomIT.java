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
package io.repsy.os.server.security.scan.sbom.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.HttpHeaders.AUTHORIZATION;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.jayway.jsonpath.JsonPath;
import io.repsy.os.AbstractIT;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockPart;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * An SBOM the publisher pushes with a version is kept as its PUBLISHED SBOM (RPS-2816), and shows
 * on the SBOM routes of the version (RPS-2815). Uploads are answered as before.
 */
@DisplayName("SBOMs a publisher pushes with a version (RPS-2816)")
class PublishedSbomIT extends AbstractIT {

  private static final String CYCLONEDX =
      "{\"bomFormat\":\"CycloneDX\",\"specVersion\":\"1.5\",\"components\":["
          + "{\"type\":\"library\",\"name\":\"guava\",\"version\":\"33.0\"},"
          + "{\"type\":\"library\",\"name\":\"slf4j\",\"version\":\"2.0\"}]}";
  private static final String SPDX =
      "{\"spdxVersion\":\"SPDX-2.3\",\"SPDXID\":\"SPDXRef-DOCUMENT\",\"name\":\"app\","
          + "\"packages\":[{\"SPDXID\":\"SPDXRef-a\",\"name\":\"openssl\",\"versionInfo\":\"3.0\","
          + "\"licenseConcluded\":\"Apache-2.0\",\"externalRefs\":[{\"referenceCategory\":"
          + "\"PACKAGE-MANAGER\",\"referenceType\":\"purl\",\"referenceLocator\":"
          + "\"pkg:deb/debian/openssl@3.0\"}]}]}";

  private static final String OCI_MANIFEST = "application/vnd.oci.image.manifest.v1+json";
  private static final String OCI_INDEX = "application/vnd.oci.image.index.v1+json";
  private static final String OCI_EMPTY = "application/vnd.oci.empty.v1+json";
  private static final String OCI_CONFIG = "application/vnd.oci.image.config.v1+json";
  private static final String OCI_LAYER = "application/vnd.oci.image.layer.v1.tar+gzip";
  private static final String IMAGE = "app";
  private static final String FORMATS = "$[?(@.source=='PUBLISHED')].format";

  @Autowired private WebApplicationContext webApplicationContext;

  private static String sha256(final byte[] bytes) throws Exception {
    return "sha256:" + HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
  }

  private static byte[] utf8(final String text) {
    return text.getBytes(StandardCharsets.UTF_8);
  }

  private String sboms(final Repo repo, final String artifact, final String version)
      throws Exception {
    return this.mockMvc
        .perform(
            get(
                    "/api/repos/{repo}/artifacts/{artifact}/versions/{version}/sboms",
                    repo.getName(),
                    artifact,
                    version)
                .header(AUTHORIZATION, this.adminBearerToken())
                .with(apiPort()))
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private String components(
      final Repo repo, final String artifact, final String version, final String format)
      throws Exception {
    return this.mockMvc
        .perform(
            get(
                    "/api/repos/{repo}/artifacts/{artifact}/versions/{version}/sboms/{format}/components",
                    repo.getName(),
                    artifact,
                    version,
                    format)
                .param("source", "PUBLISHED")
                .header(AUTHORIZATION, this.adminBearerToken())
                .with(apiPort()))
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  // Maven

  private int mavenPut(final Repo repo, final String path, final byte[] body) throws Exception {
    return this.mockMvc
        .perform(
            put("/{repo}/{path}", repo.getName(), path)
                .header(AUTHORIZATION, this.adminProtocolBearerToken())
                .contentType(MediaType.APPLICATION_OCTET_STREAM)
                .content(body)
                .with(protocolPort()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  @Test
  @DisplayName("a repo with SBOMs off keeps no published SBOM (RPS-2837)")
  void repoWithSbomsOffKeepsNone() throws Exception {
    final var repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("sbom"));
    repo.setSbomEnabled(false);
    this.repoRepository.save(repo);
    final var base = "com/example/lib/1.0.0/lib-1.0.0";

    assertThat(this.mavenPut(repo, base + ".jar", utf8("jar"))).isEqualTo(200);
    assertThat(this.mavenPut(repo, base + "-cyclonedx.json", utf8(CYCLONEDX))).isEqualTo(200);

    assertThat(JsonPath.<List<String>>read(this.sboms(repo, "com.example:lib", "1.0.0"), FORMATS))
        .isEmpty();
  }

  @Test
  @DisplayName("Maven: the -cyclonedx.json attached artifact is the version's PUBLISHED SBOM")
  void mavenCycloneDxClassifier() throws Exception {
    final var repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("sbom"));
    final var base = "com/example/lib/1.0.0/lib-1.0.0";

    assertThat(this.mavenPut(repo, base + ".jar", utf8("jar"))).isEqualTo(200);
    assertThat(this.mavenPut(repo, base + "-cyclonedx.json", utf8(CYCLONEDX))).isEqualTo(200);

    final var list = this.sboms(repo, "com.example:lib", "1.0.0");
    assertThat(JsonPath.<List<String>>read(list, FORMATS)).containsExactly("cyclonedx");
    assertThat(JsonPath.<List<Integer>>read(list, "$[?(@.source=='PUBLISHED')].componentCount"))
        .containsExactly(2);
    assertThat(
            JsonPath.<List<String>>read(
                this.components(repo, "com.example:lib", "1.0.0", "cyclonedx"),
                "$.content[*].name"))
        .containsExactly("guava", "slf4j");
  }

  @Test
  @DisplayName("Maven: an .spdx.json file is kept as an SPDX SBOM with its packages as components")
  void mavenSpdx() throws Exception {
    final var repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("sbom"));

    assertThat(this.mavenPut(repo, "com/example/lib/2.0/lib-2.0.spdx.json", utf8(SPDX)))
        .isEqualTo(200);

    assertThat(JsonPath.<List<String>>read(this.sboms(repo, "com.example:lib", "2.0"), FORMATS))
        .containsExactly("spdx");
    final var components = this.components(repo, "com.example:lib", "2.0", "spdx");
    assertThat(JsonPath.<String>read(components, "$.content[0].purl"))
        .isEqualTo("pkg:deb/debian/openssl@3.0");
    assertThat(JsonPath.<List<String>>read(components, "$.content[0].licenses"))
        .containsExactly("Apache-2.0");
  }

  @Test
  @DisplayName("Maven: an XML or non-SBOM file is stored as before and kept as no SBOM")
  void mavenNonSbomFilesAreIgnored() throws Exception {
    final var repo = this.seedRepo(RepoType.MAVEN, uniqueRepoName("sbom"));
    final var base = "com/example/lib/3.0/lib-3.0";

    assertThat(this.mavenPut(repo, base + "-cyclonedx.xml", utf8("<bom/>"))).isEqualTo(200);
    assertThat(this.mavenPut(repo, base + "-cyclonedx.json", utf8("{\"not\":\"an sbom\"}")))
        .isEqualTo(200);
    assertThat(this.mavenPut(repo, base + ".spdx.json", utf8("not json"))).isEqualTo(200);

    assertThat(this.sboms(repo, "com.example:lib", "3.0")).isEqualTo("[]");
  }

  // PyPI

  private static byte[] wheel(final String sbomEntry, final String sbom) throws IOException {
    final var out = new ByteArrayOutputStream();

    try (var zip = new ZipOutputStream(out)) {
      zip.putNextEntry(new ZipEntry("demo/__init__.py"));
      zip.write(utf8(""));
      zip.putNextEntry(new ZipEntry("demo-1.0.0.dist-info/METADATA"));
      zip.write(utf8("Name: demo\nVersion: 1.0.0\n"));
      zip.putNextEntry(new ZipEntry(sbomEntry));
      zip.write(utf8(sbom));
    }

    return out.toByteArray();
  }

  @Test
  @DisplayName("PyPI: the SBOM in .dist-info/sboms/ of a wheel (PEP 770) is kept")
  void pypiWheelSbom() throws Exception {
    final var repo = this.seedRepo(RepoType.PYPI, uniqueRepoName("sbom"));
    final var content = wheel("demo-1.0.0.dist-info/sboms/demo.cdx.json", CYCLONEDX);

    final var status =
        this.mockMvc
            .perform(
                post("/{repo}/", repo.getName())
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .with(
                        request -> {
                          request.addPart(
                              new MockPart("content", "demo-1.0.0-py3-none-any.whl", content));
                          return request;
                        })
                    .param(":action", "file_upload")
                    .param("name", "demo")
                    .param("version", "1.0.0")
                    .param("sha256_digest", sha256(content).substring("sha256:".length()))
                    .header(AUTHORIZATION, this.adminProtocolBearerToken())
                    .with(protocolPort()))
            .andReturn()
            .getResponse()
            .getStatus();

    assertThat(status).isEqualTo(200);
    assertThat(JsonPath.<List<String>>read(this.sboms(repo, "demo", "1.0.0"), FORMATS))
        .containsExactly("cyclonedx");
  }

  // Docker

  private void pushBlob(final Repo repo, final byte[] blob) throws Exception {
    final var start =
        this.mockMvc
            .perform(
                post("/v2/{repo}/{image}/blobs/uploads/", repo.getName(), IMAGE)
                    .header(AUTHORIZATION, this.adminProtocolBearerToken())
                    .with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(start.getStatus()).isEqualTo(202);
    final var location = start.getHeader("Location");
    final var uploadId = location.substring(location.lastIndexOf('/') + 1);

    final var finish =
        this.mockMvc
            .perform(
                put("/v2/{repo}/{image}/blobs/uploads/{id}", repo.getName(), IMAGE, uploadId)
                    .param("digest", sha256(blob))
                    .contentType(MediaType.APPLICATION_OCTET_STREAM)
                    .content(blob)
                    .header(AUTHORIZATION, this.adminProtocolBearerToken())
                    .with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(finish.getStatus()).isEqualTo(201);
  }

  // Without the servlet filters: the manifest handler matches the Content-Type exactly, and the
  // character-encoding filter would append a charset to it.
  private void putManifest(
      final Repo repo, final String reference, final String contentType, final String body)
      throws Exception {
    final MockHttpServletResponse response =
        MockMvcBuilders.webAppContextSetup(this.webApplicationContext)
            .build()
            .perform(
                put("/v2/{repo}/{image}/manifests/{reference}", repo.getName(), IMAGE, reference)
                    .contentType(contentType)
                    .content(utf8(body))
                    .header(AUTHORIZATION, this.adminProtocolBearerToken())
                    .with(protocolPort()))
            .andReturn()
            .getResponse();
    assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(201);
  }

  /** Pushes a one-layer image by digest and answers the digest of its manifest. */
  private String pushImage(final Repo repo) throws Exception {
    final var config = utf8("{\"architecture\":\"amd64\",\"os\":\"linux\"}");
    final var layer = utf8("layer");
    this.pushBlob(repo, config);
    this.pushBlob(repo, layer);
    final var manifest =
        "{\"schemaVersion\":2,\"mediaType\":\"%s\",\"config\":{\"mediaType\":\"%s\",\"digest\":\"%s\",\"size\":%d},\"layers\":[{\"mediaType\":\"%s\",\"digest\":\"%s\",\"size\":%d}]}"
            .formatted(
                OCI_MANIFEST,
                OCI_CONFIG,
                sha256(config),
                config.length,
                OCI_LAYER,
                sha256(layer),
                layer.length);
    final var digest = sha256(utf8(manifest));
    this.putManifest(repo, digest, OCI_MANIFEST, manifest);
    return digest;
  }

  /** An OCI artifact manifest: an empty config and one layer. */
  private String artifactManifest(
      final Repo repo, final byte[] layer, final String layerType, final String annotations)
      throws Exception {
    final var empty = utf8("{}");
    this.pushBlob(repo, empty);
    this.pushBlob(repo, layer);
    return ("{\"schemaVersion\":2,\"mediaType\":\"%s\",\"config\":{\"mediaType\":\"%s\",\"digest\":\"%s\",\"size\":2},"
            + "\"layers\":[{\"mediaType\":\"%s\",\"digest\":\"%s\",\"size\":%d%s}]}")
        .formatted(
            OCI_MANIFEST,
            OCI_EMPTY,
            sha256(empty),
            layerType,
            sha256(layer),
            layer.length,
            annotations);
  }

  @Test
  @DisplayName("Docker: the SBOM attestation of a BuildKit index is the tag's PUBLISHED SBOM")
  void dockerBuildKitAttestation() throws Exception {
    final var repo = this.seedRepo(RepoType.DOCKER, uniqueRepoName("sbom"));
    final var image = this.pushImage(repo);
    final var statement =
        utf8(
            "{\"_type\":\"https://in-toto.io/Statement/v0.1\",\"predicateType\":"
                + "\"https://spdx.dev/Document\",\"subject\":[],\"predicate\":"
                + SPDX
                + "}");
    final var attestation =
        this.artifactManifest(
            repo,
            statement,
            "application/vnd.in-toto+json",
            ",\"annotations\":{\"in-toto.io/predicate-type\":\"https://spdx.dev/Document\"}");
    final var attestationDigest = sha256(utf8(attestation));
    this.putManifest(repo, attestationDigest, OCI_MANIFEST, attestation);
    final var index =
        ("{\"schemaVersion\":2,\"mediaType\":\"%s\",\"manifests\":["
                + "{\"mediaType\":\"%s\",\"digest\":\"%s\",\"size\":1,\"platform\":{\"architecture\":\"amd64\",\"os\":\"linux\"}},"
                + "{\"mediaType\":\"%s\",\"digest\":\"%s\",\"size\":%d,\"platform\":{\"architecture\":\"unknown\",\"os\":\"unknown\"},"
                + "\"annotations\":{\"vnd.docker.reference.type\":\"attestation-manifest\",\"vnd.docker.reference.digest\":\"%s\"}}]}")
            .formatted(
                OCI_INDEX,
                OCI_MANIFEST,
                image,
                OCI_MANIFEST,
                attestationDigest,
                attestation.length(),
                image);

    this.putManifest(repo, "v1", OCI_INDEX, index);

    assertThat(JsonPath.<List<String>>read(this.sboms(repo, IMAGE, "v1"), FORMATS))
        .containsExactly("spdx");
  }

  @Test
  @DisplayName("Docker: a cosign sha256-<digest>.sbom tag is the SBOM of the tags of that digest")
  void dockerCosignSbomTag() throws Exception {
    final var repo = this.seedRepo(RepoType.DOCKER, uniqueRepoName("sbom"));
    final var image = this.pushImage(repo);
    this.retag(repo, image, "v2");
    final var sbom =
        this.artifactManifest(repo, utf8(CYCLONEDX), "application/vnd.cyclonedx+json", "");

    this.putManifest(repo, image.replace(':', '-') + ".sbom", OCI_MANIFEST, sbom);

    assertThat(JsonPath.<List<String>>read(this.sboms(repo, IMAGE, "v2"), FORMATS))
        .containsExactly("cyclonedx");
  }

  /**
   * Tags the manifest {@code digest} as {@code tag}, as {@code docker push} of a known image does.
   */
  private void retag(final Repo repo, final String digest, final String tag) throws Exception {
    final var manifest =
        this.mockMvc
            .perform(
                get("/v2/{repo}/{image}/manifests/{reference}", repo.getName(), IMAGE, digest)
                    .header("Accept", OCI_MANIFEST)
                    .header(AUTHORIZATION, this.adminProtocolBearerToken())
                    .with(protocolPort()))
            .andReturn()
            .getResponse()
            .getContentAsString();
    this.putManifest(repo, tag, OCI_MANIFEST, manifest);
  }
}
