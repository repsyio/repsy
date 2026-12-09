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
package io.repsy.os.shared.audit.post_processors;

import io.repsy.libs.protocol.router.ProcessorResult;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.libs.protocol.router.ProtocolProcessor;
import io.repsy.libs.protocol.router.ProtocolProvider;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.protocols.maven.shared.utils.MavenFileNameUtils;
import io.repsy.protocols.maven.shared.utils.MavenGavUtils;
import io.repsy.protocols.shared.constants.ProtocolAuditActions;
import io.repsy.protocols.shared.dtos.ProtocolAuditEvent;
import io.repsy.protocols.shared.handlers.HandlerPropertyKeys;
import io.repsy.protocols.shared.repo.dtos.BaseRepoInfo;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.utils.BlobDigests;
import io.repsy.protocols.shared.utils.ProtocolAuditUtils;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.maven.index.artifact.Gav;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/**
 * Records the audit events of a protocol request that succeeded (RPS-2847): the version it
 * published, and the events its facade or handler left on the context ({@link ProtocolAuditUtils}).
 * The post-processors run only after the handler returned, so a failed upload records nothing.
 *
 * <p>A publish is one event per version, not per file:
 *
 * <ul>
 *   <li>Maven: the POM of the version (one per release, one per SNAPSHOT build); jars, sources,
 *       checksums, signatures and {@code maven-metadata.xml} add none.
 *   <li>Docker and OCI: one {@code docker.tag.push} per tag; blobs and a push by digest add none.
 *   <li>Every other format: the request that published the version (PyPI: each file of a release is
 *       its own upload, so its own event).
 * </ul>
 */
@Component
public class AuditPostProcessor extends ProtocolProcessor {

  // Before ArtifactPushedEventPostProcessor (MAX_VALUE - 2), UsagePostProcessor and the H2
  // checkpoint, which must stay last.
  private static final int PRIORITY = Integer.MAX_VALUE - 3;
  private static final String ARTIFACT_NAME = "artifactName";
  private static final String ARTIFACT_VERSION = "artifactVersion";
  private static final String POM_EXTENSION = "pom";

  private final AuditEventService auditEventService;

  public AuditPostProcessor(
      final AuditEventService auditEventService, final List<ProtocolProvider> protocolProviders) {

    this.auditEventService = auditEventService;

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

    final var events = ProtocolAuditUtils.events(context);
    final var writeOperation =
        (boolean) properties.getOrDefault(HandlerPropertyKeys.WRITE_OPERATION, false);

    if (events.isEmpty() && !writeOperation) {
      return ProcessorResult.next();
    }

    final BaseRepoInfo<UUID> repoInfo = ProtocolContextUtils.getRepoInfo(context);

    if (writeOperation) {
      this.recordPublish(context, repoInfo);
    }

    for (final var event : events) {
      this.record(repoInfo, event);
    }

    return ProcessorResult.next();
  }

  private void recordPublish(final ProtocolContext context, final BaseRepoInfo<UUID> repoInfo) {

    final var published =
        repoInfo.getType() == RepoType.MAVEN
            ? publishedPom(context)
            : publishedVersion(context, repoInfo.getType());

    if (published != null) {
      this.record(repoInfo, published);
    }
  }

  private void record(final BaseRepoInfo<UUID> repoInfo, final ProtocolAuditEvent event) {

    this.auditEventService.record(
        event.action(),
        AuditTarget.inRepo(
            event.targetType(), event.targetName(), repoInfo.getStorageKey(), repoInfo.getName()),
        event.details());
  }

  /** The version a non-Maven request published, from what its facade put on the context. */
  private static @Nullable ProtocolAuditEvent publishedVersion(
      final ProtocolContext context, final RepoType repoType) {

    final var artifactName = context.<String>getProperty(ARTIFACT_NAME);
    final var artifactVersion = context.<String>getProperty(ARTIFACT_VERSION);

    if (artifactName == null
        || artifactVersion == null
        || BlobDigests.startsWithDigestPrefix(artifactVersion)) {
      return null;
    }

    final var action =
        repoType == RepoType.DOCKER
            ? ProtocolAuditActions.DOCKER_TAG_PUSH
            : ProtocolAuditActions.PACKAGE_VERSION_PUBLISH;

    return ProtocolAuditEvent.onVersion(action, artifactName, artifactVersion);
  }

  /**
   * The version a Maven request published: only the upload of its POM is one. A SNAPSHOT build is
   * named by its timestamped version, so each build is an event of its own.
   */
  private static @Nullable ProtocolAuditEvent publishedPom(final ProtocolContext context) {

    final var path = ProtocolContextUtils.getRelativePath(context).getPath();

    if (MavenFileNameUtils.isChecksumFile(path)) {
      return null;
    }

    final var gav = MavenGavUtils.convertPathToGav(path);

    if (gav == null || !isPom(gav)) {
      return null;
    }

    return ProtocolAuditEvent.onVersion(
        ProtocolAuditActions.PACKAGE_VERSION_PUBLISH,
        gav.getGroupId() + ":" + gav.getArtifactId(),
        gav.getVersion());
  }

  /** The POM itself: not its checksum or signature, and no classified file. */
  private static boolean isPom(final Gav gav) {
    return !gav.isHash()
        && !gav.isSignature()
        && gav.getClassifier() == null
        && POM_EXTENSION.equals(gav.getExtension());
  }
}
