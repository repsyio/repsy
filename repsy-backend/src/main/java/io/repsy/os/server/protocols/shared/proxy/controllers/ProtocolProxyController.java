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
package io.repsy.os.server.protocols.shared.proxy.controllers;

import static io.repsy.protocols.shared.repo.dtos.Permission.MANAGE;

import io.repsy.core.web.http.ResponseEntities;
import io.repsy.core.web.paging.SortValidator;
import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.ProxyForm;
import io.repsy.os.generated.model.ProxyItem;
import io.repsy.os.generated.model.ProxyUpdateForm;
import io.repsy.os.generated.model.SettingProxyForm;
import io.repsy.os.server.protocols.shared.aop.config.RepoOperation;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.utils.MultiPortNames;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.data.web.PagedModel;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The upstream proxies of a repository: {@code /proxies} is the collection, {@code /proxy} is the
 * switch of the whole feature on the repository (each entry keeps its own {@code active} flag).
 */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/repos/{repoName}")
@SuppressWarnings("java:S6856")
public class ProtocolProxyController {

  private static final Set<String> SORT_PROPERTIES =
      Set.of("id", "url", "active", "priority", "createdAt");

  private final RepoTxService repoTxService;
  private final ProxyService proxyService;

  @PatchMapping("/proxy")
  @RepoOperation(permission = MANAGE)
  public ResponseEntity<Void> updateProxy(
      final RepoInfo repoInfo, @RequestBody @Valid final SettingProxyForm form) {

    this.repoTxService.updateProxyEnabled(repoInfo.getId(), form.getProxyEnabled());
    return ResponseEntities.noContent();
  }

  @PostMapping("/proxies")
  @RepoOperation(permission = MANAGE)
  public ResponseEntity<ProxyItem> createProxy(
      final RepoInfo repoInfo, @RequestBody @Valid final ProxyForm form) {

    final var created = this.proxyService.create(repoInfo, form);

    return ResponseEntities.created(
        URI.create("/api/repos/" + repoInfo.getName() + "/proxies/" + created.getId()), created);
  }

  @PutMapping("/proxies/priorities")
  @RepoOperation(permission = MANAGE)
  public ResponseEntity<Void> updatePriorities(
      final RepoInfo repoInfo, @RequestBody final List<UUID> orderedProxyIds) {

    this.proxyService.updatePriorities(repoInfo, orderedProxyIds);
    return ResponseEntities.noContent();
  }

  @GetMapping("/proxies")
  @RepoOperation(permission = MANAGE)
  public PagedModel<ProxyItem> listProxies(
      final RepoInfo repoInfo, @PageableDefault(sort = "priority") final Pageable pageable) {

    SortValidator.requireSortableBy(pageable, SORT_PROPERTIES);
    return new PagedModel<>(this.proxyService.list(repoInfo.getId(), pageable));
  }

  @GetMapping("/proxies/{proxyId}")
  @RepoOperation(permission = MANAGE)
  public ProxyItem getProxy(final RepoInfo repoInfo, @PathVariable final UUID proxyId) {
    return this.proxyService.get(repoInfo.getId(), proxyId);
  }

  @PatchMapping("/proxies/{proxyId}")
  @RepoOperation(permission = MANAGE)
  public ProxyItem updateProxyEntry(
      final RepoInfo repoInfo,
      @PathVariable final UUID proxyId,
      @RequestBody @Valid final ProxyUpdateForm form) {

    return this.proxyService.update(repoInfo, proxyId, form);
  }

  @DeleteMapping("/proxies/{proxyId}")
  @RepoOperation(permission = MANAGE)
  public ResponseEntity<Void> deleteProxy(
      final RepoInfo repoInfo, @PathVariable final UUID proxyId) {

    this.proxyService.delete(repoInfo, proxyId);
    return ResponseEntities.noContent();
  }
}
