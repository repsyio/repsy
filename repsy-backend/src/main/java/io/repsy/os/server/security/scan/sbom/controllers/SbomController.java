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
package io.repsy.os.server.security.scan.sbom.controllers;

import io.repsy.core.web.paging.SortValidator;
import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.SbomComponentItem;
import io.repsy.os.generated.model.SbomItem;
import io.repsy.os.server.protocols.shared.aop.config.RepoOperation;
import io.repsy.os.server.security.scan.sbom.dtos.SbomSource;
import io.repsy.os.server.security.scan.sbom.services.ArtifactSbomService;
import io.repsy.os.server.security.scan.sbom.services.ArtifactSbomTxService;
import io.repsy.os.server.security.scan.sbom.utils.SbomDocumentUtils;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.utils.MultiPortNames;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.core.io.InputStreamResource;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The SBOMs of versions (RPS-2815): the list, the document and its components. Readable as the
 * scans of the version are ({@code scan:read}).
 */
@RestController
@RestApiPort(MultiPortNames.PORT_API)
@RequiredArgsConstructor
@RequestMapping("/api/repos")
@SuppressWarnings("java:S6856")
public class SbomController {

  private static final String VERSION_PATH =
      "/{repoName}/artifacts/{artifactName}/versions/{version}";
  private static final String SCOPED_VERSION_PATH =
      "/{repoName}/scopes/{scope}/artifacts/{artifactName}/versions/{version}";

  private final ArtifactSbomTxService sbomTxService;
  private final ArtifactSbomService sbomService;

  private static String scopedName(final String scope, final String artifactName) {
    return "@" + scope + "/" + artifactName;
  }

  @GetMapping(VERSION_PATH + "/sboms")
  @RepoOperation(scanRead = true)
  public ResponseEntity<List<SbomItem>> listSboms(
      final RepoInfo repoInfo,
      @PathVariable final String artifactName,
      @PathVariable final String version) {

    return ResponseEntity.ok(
        this.sbomTxService.listSboms(repoInfo.getStorageKey(), artifactName, version));
  }

  @GetMapping(SCOPED_VERSION_PATH + "/sboms")
  @RepoOperation(scanRead = true)
  public ResponseEntity<List<SbomItem>> listScopedSboms(
      final RepoInfo repoInfo,
      @PathVariable final String scope,
      @PathVariable final String artifactName,
      @PathVariable final String version) {

    return ResponseEntity.ok(
        this.sbomTxService.listSboms(
            repoInfo.getStorageKey(), scopedName(scope, artifactName), version));
  }

  @GetMapping(VERSION_PATH + "/sboms/{format}")
  @RepoOperation(scanRead = true)
  public ResponseEntity<InputStreamResource> downloadSbom(
      final RepoInfo repoInfo,
      @PathVariable final String artifactName,
      @PathVariable final String version,
      @PathVariable final String format,
      @RequestParam(required = false) final @Nullable SbomSource source,
      @RequestHeader(name = HttpHeaders.ACCEPT, required = false) final @Nullable String accept) {

    return this.download(repoInfo, artifactName, artifactName, version, format, source, accept);
  }

  @GetMapping(SCOPED_VERSION_PATH + "/sboms/{format}")
  @RepoOperation(scanRead = true)
  public ResponseEntity<InputStreamResource> downloadScopedSbom(
      final RepoInfo repoInfo,
      @PathVariable final String scope,
      @PathVariable final String artifactName,
      @PathVariable final String version,
      @PathVariable final String format,
      @RequestParam(required = false) final @Nullable SbomSource source,
      @RequestHeader(name = HttpHeaders.ACCEPT, required = false) final @Nullable String accept) {

    return this.download(
        repoInfo,
        scopedName(scope, artifactName),
        scope + "-" + artifactName,
        version,
        format,
        source,
        accept);
  }

  @GetMapping(VERSION_PATH + "/sboms/{format}/components")
  @RepoOperation(scanRead = true)
  public ResponseEntity<PagedModel<SbomComponentItem>> listSbomComponents(
      final RepoInfo repoInfo,
      @PathVariable final String artifactName,
      @PathVariable final String version,
      @PathVariable final String format,
      @RequestParam(required = false) final @Nullable SbomSource source,
      @RequestParam(required = false) final @Nullable String q,
      @RequestParam(required = false) final @Nullable String license,
      @PageableDefault final Pageable pageable) {

    return this.components(repoInfo, artifactName, version, format, source, q, license, pageable);
  }

  @GetMapping(SCOPED_VERSION_PATH + "/sboms/{format}/components")
  @RepoOperation(scanRead = true)
  @SuppressWarnings("java:S107") // the route's own parameters
  public ResponseEntity<PagedModel<SbomComponentItem>> listScopedSbomComponents(
      final RepoInfo repoInfo,
      @PathVariable final String scope,
      @PathVariable final String artifactName,
      @PathVariable final String version,
      @PathVariable final String format,
      @RequestParam(required = false) final @Nullable SbomSource source,
      @RequestParam(required = false) final @Nullable String q,
      @RequestParam(required = false) final @Nullable String license,
      @PageableDefault final Pageable pageable) {

    return this.components(
        repoInfo, scopedName(scope, artifactName), version, format, source, q, license, pageable);
  }

  private ResponseEntity<InputStreamResource> download(
      final RepoInfo repoInfo,
      final String artifactName,
      final String fileStem,
      final String version,
      final String format,
      final @Nullable SbomSource source,
      final @Nullable String accept) {

    final var repoId = repoInfo.getStorageKey();
    final var sbom = this.sbomTxService.getSbom(repoId, artifactName, version, format, source);
    final var document =
        this.sbomService.openDocument(repoInfo.getType().name(), repoId, sbom.storageKey());
    final var disposition =
        ContentDisposition.attachment()
            .filename(fileName(fileStem, version, sbom.format()))
            .build();

    return ResponseEntity.ok()
        .contentType(responseType(sbom.format(), accept))
        .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
        .body(new InputStreamResource(document));
  }

  @SuppressWarnings("java:S107") // the route's own parameters
  private ResponseEntity<PagedModel<SbomComponentItem>> components(
      final RepoInfo repoInfo,
      final String artifactName,
      final String version,
      final String format,
      final @Nullable SbomSource source,
      final @Nullable String q,
      final @Nullable String license,
      final Pageable pageable) {

    SortValidator.requireSortableBy(pageable, ArtifactSbomService.COMPONENT_SORT_PROPERTIES);

    final var repoId = repoInfo.getStorageKey();
    final var sbom = this.sbomTxService.getSbom(repoId, artifactName, version, format, source);
    final var page =
        this.sbomService.listComponents(
            repoInfo.getType().name(), repoId, sbom, q, license, pageable);

    return ResponseEntity.ok(new PagedModel<>(page));
  }

  /**
   * The media type of a download: {@code application/json} when the caller asks for it and not for
   * the SBOM media type, else the SBOM media type. The panel asks for {@code application/json},
   * because download-manager browser extensions take over a response of the SBOM media type and the
   * panel's request then never ends (RPS-2857).
   */
  static MediaType responseType(final String format, final @Nullable String accept) {
    final var own = MediaType.parseMediaType(SbomDocumentUtils.mediaType(format));

    if (accept == null || accept.isBlank()) {
      return own;
    }

    final List<MediaType> accepted;

    try {
      accepted = MediaType.parseMediaTypes(accept);
    } catch (final InvalidMediaTypeException exception) {
      return own;
    }

    final var asksJson =
        accepted.stream().anyMatch(type -> type.equalsTypeAndSubtype(MediaType.APPLICATION_JSON));
    final var asksOwn = accepted.stream().anyMatch(type -> type.equalsTypeAndSubtype(own));

    return asksJson && !asksOwn ? MediaType.APPLICATION_JSON : own;
  }

  /**
   * {@code <artifact>-<version>.cdx.json} (or {@code .spdx.json}), with anything but letters,
   * digits, dot and dash as _.
   */
  static String fileName(final String fileStem, final String version, final String format) {
    return (fileStem + "-" + version).replaceAll("[^A-Za-z0-9._-]", "_")
        + SbomDocumentUtils.fileSuffix(format);
  }
}
