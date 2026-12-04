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

import static org.springframework.http.HttpHeaders.AUTHORIZATION;

import io.repsy.core.web.paging.SortValidator;
import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.SbomComponentMatchItem;
import io.repsy.os.server.security.scan.sbom.dtos.SbomComponentMatch;
import io.repsy.os.server.security.scan.sbom.services.ArtifactSbomTxService;
import io.repsy.os.shared.auth.PanelAuthHelper;
import io.repsy.os.shared.utils.MultiPortNames;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The component search across the SBOMs of every repo (RPS-2818). Every signed-in user of Repsy OS
 * reads every repo, so a login or a personal access token with {@code repo:read} sees every match.
 */
@RestController
@RestApiPort(MultiPortNames.PORT_API)
@RequiredArgsConstructor
@RequestMapping("/api/security")
public class SbomComponentSearchController {

  private static final Set<String> SORT_PROPERTIES = Set.of("name", "version", "purl");

  private final PanelAuthHelper panelAuthHelper;
  private final ArtifactSbomTxService sbomTxService;

  @GetMapping("/components")
  public ResponseEntity<PagedModel<SbomComponentMatchItem>> searchSbomComponents(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @RequestParam(required = false) final @Nullable String componentVersion,
      @RequestParam(required = false) final @Nullable String q,
      @PageableDefault(sort = "name") final Pageable pageable) {

    this.panelAuthHelper.authenticateRepoReader(authHeader);

    SortValidator.requireSortableBy(pageable, SORT_PROPERTIES);

    final var matches =
        this.sbomTxService
            .searchComponents(q, componentVersion, pageable)
            .map(SbomComponentSearchController::toItem);

    return ResponseEntity.ok(new PagedModel<>(matches));
  }

  private static SbomComponentMatchItem toItem(final SbomComponentMatch match) {
    return new SbomComponentMatchItem()
        .repoName(match.repoName())
        .repoType(match.repoType())
        .artifactName(match.artifactName())
        .artifactVersion(match.artifactVersion())
        .format(match.format())
        .source(io.repsy.os.generated.model.SbomSource.valueOf(match.source().name()))
        .name(match.name())
        .version(match.version())
        .purl(match.purl())
        .type(match.type());
  }
}
