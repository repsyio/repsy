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
import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.libs.storage.core.dtos.RelativePath;
import io.repsy.libs.storage.core.dtos.StorageItemInfo;
import io.repsy.os.generated.model.CacheStatsInfo;
import io.repsy.os.generated.model.SettingsCacheForm;
import io.repsy.os.server.protocols.shared.aop.config.RepoOperation;
import io.repsy.os.server.protocols.shared.proxy.services.ProxyCacheService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.utils.MultiPortNames;
import io.repsy.protocols.shared.repo.dtos.RepoScope;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The cache of a proxy repository. */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequiredArgsConstructor
@RequestMapping("/api/repos/{repoName}/cache")
@SuppressWarnings("java:S6856")
public class ProtocolCacheController {

  private final RepoTxService repoTxService;
  private final ProxyCacheService proxyCacheService;

  @PatchMapping
  @RepoOperation(permission = MANAGE)
  public ResponseEntity<Void> updateCache(
      final RepoInfo repoInfo, @RequestBody @Valid final SettingsCacheForm form) {

    this.repoTxService.updateCacheEnabled(repoInfo.getId(), form.getCacheEnabled());
    return ResponseEntities.noContent();
  }

  @DeleteMapping
  @RepoOperation(permission = MANAGE)
  public ResponseEntity<Void> clear(final RepoInfo repoInfo) {

    this.proxyCacheService.clear(repoInfo);

    return ResponseEntities.accepted(
        URI.create("/api/repos/" + repoInfo.getName() + "/cache/stats"));
  }

  @GetMapping("/stats")
  @RepoOperation(permission = MANAGE)
  public CacheStatsInfo listStats(final RepoInfo repoInfo) {
    return this.proxyCacheService.getStats(repoInfo);
  }

  @GetMapping("/browse")
  @RepoOperation(permission = MANAGE, scope = RepoScope.MAVEN)
  public List<StorageItemInfo> browseContents(
      final RepoInfo repoInfo, @RequestParam(defaultValue = "/") final String path) {

    return this.proxyCacheService.list(repoInfo, new RelativePath(path));
  }
}
