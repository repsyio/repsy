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
package io.repsy.os.server.protocols.pypi.protocol.facades;

import freemarker.template.TemplateException;
import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.protocol.router.ProtocolContext;
import io.repsy.os.server.protocols.pypi.shared.proxy.services.PypiProxyService;
import io.repsy.os.server.protocols.pypi.shared.storage.services.PypiStorageService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.protocols.pypi.protocol.facades.AbstractPypiProtocolFacade;
import io.repsy.protocols.pypi.shared.proxy.PypiIndexFile;
import io.repsy.protocols.pypi.shared.proxy.PypiIndexPage;
import io.repsy.protocols.pypi.shared.python_package.services.PypiPackageService;
import io.repsy.protocols.pypi.shared.utils.PypiPackageUtils;
import io.repsy.protocols.shared.utils.ProtocolContextUtils;
import java.io.IOException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.SneakyThrows;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;

@Component
public class PypiProtocolFacade extends AbstractPypiProtocolFacade<UUID, UUID> {

  private final PypiStorageService pypiStorageService;
  private final PypiProxyService pypiProxyService;

  public PypiProtocolFacade(
      final PypiStorageService pypiStorageService,
      final PypiPackageService<UUID, UUID> pypiPackageService,
      final PypiProxyService pypiProxyService) {

    super(pypiStorageService, pypiPackageService);
    this.pypiStorageService = pypiStorageService;
    this.pypiProxyService = pypiProxyService;
  }

  @Override
  public ByteArrayResource getPackageList(
      final ProtocolContext context, final String packageNormalizedName)
      throws IOException, TemplateException {

    try {
      return super.getPackageList(context, packageNormalizedName);
    } catch (final ItemNotFoundException e) {
      final var index = this.findIndex(context, packageNormalizedName).orElseThrow(() -> e);

      return new ByteArrayResource(
          PypiIndexPage.render(
              packageNormalizedName, this.pypiStorageService.buildRepoUri(repoOf(context)), index));
    }
  }

  @Override
  @SneakyThrows
  public boolean packageExists(final ProtocolContext context, final String packageNormalizedName) {

    return super.packageExists(context, packageNormalizedName)
        || this.findIndex(context, packageNormalizedName).isPresent();
  }

  @Override
  public Resource downloadArchiveFile(
      final ProtocolContext context, final String packageName, final String fileName)
      throws IOException {

    try {
      return super.downloadArchiveFile(context, packageName, fileName);
    } catch (final ItemNotFoundException e) {
      final var normalizedName = PypiPackageUtils.normalizePackageName(packageName);

      if (!this.mayAskUpstream(context, normalizedName)) {
        throw e;
      }

      return this.pypiProxyService
          .findFile(repoOf(context), normalizedName, fileName)
          .orElseThrow(() -> e);
    }
  }

  @Override
  public long getArchiveFileLength(
      final ProtocolContext context, final String packageName, final String fileName)
      throws IOException {

    try {
      return super.downloadArchiveFile(context, packageName, fileName).contentLength();
    } catch (final ItemNotFoundException e) {
      final var normalizedName = PypiPackageUtils.normalizePackageName(packageName);

      if (!this.mayAskUpstream(context, normalizedName)) {
        throw e;
      }

      return this.pypiProxyService
          .findFileLength(repoOf(context), normalizedName, fileName)
          .orElseThrow(() -> e);
    }
  }

  private Optional<List<PypiIndexFile>> findIndex(
      final ProtocolContext context, final String normalizedName) throws IOException {

    return this.mayAskUpstream(context, normalizedName)
        ? this.pypiProxyService.findIndex(repoOf(context), normalizedName)
        : Optional.empty();
  }

  /**
   * A project the repository holds is its own, with every release: an upstream project of the same
   * name is neither mixed with it nor served in its place.
   */
  private boolean mayAskUpstream(final ProtocolContext context, final String normalizedName) {
    return repoOf(context).isProxyEnabled() && !super.packageExists(context, normalizedName);
  }

  private static RepoInfo repoOf(final ProtocolContext context) {
    return (RepoInfo) ProtocolContextUtils.<UUID>getRepoInfo(context);
  }
}
