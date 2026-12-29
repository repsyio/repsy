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
package io.repsy.os.server.protocols.helm.protocol.facades;

import com.github.f4b6a3.uuid.UuidCreator;
import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.os.server.protocols.helm.shared.proxy.services.HelmProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.helm.protocol.facades.AbstractHelmProtocolTxFacade;
import io.repsy.protocols.helm.shared.chart.dtos.HelmChartInfo;
import io.repsy.protocols.helm.shared.chart.dtos.HelmChartMetadata;
import io.repsy.protocols.helm.shared.chart.services.AbstractHelmChartFilesService;
import io.repsy.protocols.helm.shared.chart.services.ChartService;
import io.repsy.protocols.helm.shared.index.dtos.HelmIndexInfo;
import io.repsy.protocols.helm.shared.oci.dtos.HelmOciBlobForm;
import io.repsy.protocols.helm.shared.oci.dtos.HelmOciBlobInfo;
import io.repsy.protocols.helm.shared.oci.dtos.HelmOciManifestPushForm;
import io.repsy.protocols.helm.shared.oci.dtos.HelmOciManifestPushResult;
import io.repsy.protocols.helm.shared.oci.services.OciBlobService;
import io.repsy.protocols.helm.shared.oci.services.OciManifestService;
import io.repsy.protocols.helm.shared.storage.services.HelmStorageService;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import java.io.IOException;
import java.io.InputStream;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Service("helmProtocolTxFacade")
@Transactional(readOnly = true)
public class HelmProtocolTxFacade extends AbstractHelmProtocolTxFacade<UUID> {

  private final HelmProxyService helmProxyService;

  public HelmProtocolTxFacade(
      final HelmStorageService helmStorageServiceImpl,
      final ChartService<UUID> helmChartService,
      final OciBlobService<UUID> helmOciBlobService,
      final OciManifestService<UUID> helmOciManifestService,
      final AbstractHelmChartFilesService<UUID> helmChartFilesService,
      final HelmProxyService helmProxyService) {
    super(
        helmStorageServiceImpl,
        helmChartService,
        helmOciBlobService,
        helmOciManifestService,
        helmChartFilesService);
    this.helmProxyService = helmProxyService;
  }

  @Override
  public HelmIndexInfo generateIndex(final ProtocolContext context) {
    return super.generateIndex(context);
  }

  /** No transaction is opened, as an upstream may be asked. */
  @Override
  @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
  public Optional<Resource> findMergedIndex(final ProtocolContext context, final HelmIndexInfo own)
      throws IOException {

    final var repoInfo = repoOf(context);

    return repoInfo.isProxyEnabled()
        ? this.helmProxyService.findIndex(repoInfo, own)
        : Optional.empty();
  }

  /** No transaction is opened, as an upstream may be asked. */
  @Override
  @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
  public Resource getChart(final ProtocolContext context, final String filename)
      throws IOException {

    try {
      return super.getChart(context, filename);
    } catch (final ItemNotFoundException e) {
      final var repoInfo = requireProxy(context, e);

      return this.helmProxyService
          .findChart(repoInfo, this.chartNamesOf(repoInfo), filename)
          .orElseThrow(() -> e);
    }
  }

  /** No transaction is opened, as an upstream may be asked. */
  @Override
  @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
  public long getChartLength(final ProtocolContext context, final String filename)
      throws IOException {

    try {
      return super.getChart(context, filename).contentLength();
    } catch (final ItemNotFoundException e) {
      final var repoInfo = requireProxy(context, e);

      return this.helmProxyService
          .findChartLength(repoInfo, this.chartNamesOf(repoInfo), filename)
          .orElseThrow(() -> e);
    }
  }

  private static RepoInfo requireProxy(
      final ProtocolContext context, final ItemNotFoundException notFound) {

    final var repoInfo = repoOf(context);

    if (!repoInfo.isProxyEnabled()) {
      throw notFound;
    }

    return repoInfo;
  }

  private Set<String> chartNamesOf(final RepoInfo repoInfo) {
    return this.chartService.findAllByRepoId(repoInfo.getId()).stream()
        .map(HelmChartInfo::name)
        .collect(Collectors.toSet());
  }

  private static RepoInfo repoOf(final ProtocolContext context) {
    return (RepoInfo) ProtocolContextUtils.<UUID>getRepoInfo(context);
  }

  @Override
  @Transactional(rollbackFor = IOException.class)
  public HelmChartInfo pushChart(
      final ProtocolContext context,
      final HelmChartMetadata metadata,
      final String digest,
      final InputStream chartStream,
      final long size)
      throws IOException {
    return super.pushChart(context, metadata, digest, chartStream, size);
  }

  @Override
  @Transactional(rollbackFor = IOException.class)
  public void deleteChart(final ProtocolContext context, final String name, final String version)
      throws IOException {
    super.deleteChart(context, name, version);
  }

  @Override
  public UUID startBlobUpload(final ProtocolContext context) {
    return UuidCreator.getTimeOrderedEpoch();
  }

  @Override
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public long uploadBlobChunk(
      final ProtocolContext context,
      final UUID uploadId,
      final InputStream stream,
      final long contentLength)
      throws IOException {
    return super.uploadBlobChunk(context, uploadId, stream, contentLength);
  }

  @Override
  @Transactional(rollbackFor = IOException.class)
  public HelmOciBlobInfo finalizeBlob(
      final ProtocolContext context,
      final UUID uploadId,
      final String digest,
      final String mediaType,
      final InputStream stream,
      final long contentLength)
      throws IOException {
    return super.finalizeBlob(context, uploadId, digest, mediaType, stream, contentLength);
  }

  @Override
  @Transactional
  public HelmOciBlobInfo getOrCreateBlob(final HelmOciBlobForm form, final UUID repoId) {
    return super.getOrCreateBlob(form, repoId);
  }

  @Override
  @Transactional(rollbackFor = IOException.class)
  public HelmOciManifestPushResult pushManifest(
      final ProtocolContext context, final HelmOciManifestPushForm form, final byte[] contentBytes)
      throws IOException {
    return super.pushManifest(context, form, contentBytes);
  }

  @Override
  @Transactional(propagation = Propagation.NOT_SUPPORTED)
  public Resource getBlob(final ProtocolContext context, final String digest) throws IOException {
    return super.getBlob(context, digest);
  }
}
