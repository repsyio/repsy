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
package io.repsy.os.server.security.shared.postprocessors;

import io.repsy.libs.protocol.router.ProcessorResult;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.libs.protocol.router.ProtocolProcessor;
import io.repsy.libs.protocol.router.ProtocolProvider;
import io.repsy.os.server.security.scan.sbom.dtos.PublishedSbomUpload;
import io.repsy.os.server.security.scan.sbom.services.PublishedSbomDiscoveryService;
import io.repsy.os.server.shared.utils.UrlPropertiesUtils;
import io.repsy.protocols.shared.handlers.HandlerPropertyKeys;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import java.util.Set;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * Hands every successful write to a Maven, PyPI or Docker repo to {@link
 * PublishedSbomDiscoveryService}, which keeps an SBOM the publisher pushed (RPS-2816). It runs
 * whether or not the repo is scanned. A failure is logged and never fails the upload.
 */
@Slf4j
@Component
public class PublishedSbomPostProcessor extends ProtocolProcessor {

  // Before ArtifactPushedEventPostProcessor, UsagePostProcessor and H2CheckpointPostProcessor.
  private static final int PRIORITY = Integer.MAX_VALUE - 3;
  private static final Set<String> REPO_TYPES = Set.of("MAVEN", "PYPI", "DOCKER");

  private final PublishedSbomDiscoveryService discoveryService;

  public PublishedSbomPostProcessor(
      final PublishedSbomDiscoveryService discoveryService,
      final List<ProtocolProvider> protocolProviders) {

    this.discoveryService = discoveryService;

    for (final var protocolProvider : protocolProviders) {
      protocolProvider.registerPostProcessor(this);
    }
  }

  @Override
  protected int getPriority() {
    return PRIORITY;
  }

  @Override
  protected ProcessorResult process(
      final ProtocolContext context,
      final HttpServletRequest request,
      final HttpServletResponse response,
      final Map<String, Object> properties) {

    if (!(boolean) properties.getOrDefault(HandlerPropertyKeys.WRITE_OPERATION, false)) {
      return ProcessorResult.next();
    }

    final var repoInfo = UrlPropertiesUtils.getRepoInfo(context);
    final var repoType = repoInfo.getType().name();

    // RPS-2837: a repo with SBOMs off keeps none, so nothing is looked for.
    if (!REPO_TYPES.contains(repoType) || !repoInfo.isSbomEnabled()) {
      return ProcessorResult.next();
    }

    final var upload =
        new PublishedSbomUpload(
            repoInfo.getStorageKey(),
            repoType,
            repoInfo.getName(),
            UrlPropertiesUtils.getRelativePath(context).getPath(),
            context.getProperty("artifactName"),
            context.getProperty("artifactVersion"),
            context.getProperty("storagePath"));

    try {
      this.discoveryService.discover(upload);
    } catch (final RuntimeException exception) {
      log.warn(
          "Failed to look for a published SBOM in {} of repo {}",
          upload.relativePath(),
          upload.repoName(),
          exception);
    }

    return ProcessorResult.next();
  }
}
