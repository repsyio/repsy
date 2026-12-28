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
package io.repsy.os.server.protocols.shared.proxy.services;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.libs.proxy.http.OutboundUrlValidator;
import io.repsy.libs.proxy.upstream.Upstream;
import io.repsy.os.generated.model.ProxyForm;
import io.repsy.os.generated.model.ProxyItem;
import io.repsy.os.generated.model.ProxyUpdateForm;
import io.repsy.os.server.protocols.shared.proxy.entities.Proxy;
import io.repsy.os.server.protocols.shared.proxy.mappers.ProxyMapper;
import io.repsy.os.server.protocols.shared.proxy.repositories.ProxyRepository;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.repo.services.RepoTxService;
import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The upstreams of a proxy repository (RPS-2977). */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class ProxyService {

  private static final int CONNECTION_TIMEOUT_DEFAULT = 25_000;

  private final RepoTxService repoTxService;
  private final ProxyRepository proxyRepository;
  private final ProxyMapper proxyMapper;
  private final SecretCipherService secretCipherService;
  private final OutboundUrlValidator outboundUrlValidator;
  private final AuditEventService auditEventService;

  @Transactional
  public ProxyItem create(final RepoInfo repoInfo, final ProxyForm form) {

    this.repoTxService.requireProxySupport(repoInfo.getType());
    this.outboundUrlValidator.validate(form.getUrl());

    if (this.proxyRepository.existsByRepoIdAndUrl(repoInfo.getId(), form.getUrl())) {
      throw new ItemAlreadyExistException(ErrorConstants.PROXY_EXISTS);
    }

    final var proxy = new Proxy();
    proxy.setRepo(this.repoTxService.requireRepo(repoInfo.getId()));
    proxy.setUrl(form.getUrl());
    proxy.setActive(Boolean.TRUE.equals(form.getActive()));
    proxy.setPriority(this.nextPriority(repoInfo.getId()));
    proxy.setSslValidationDisabled(Boolean.TRUE.equals(form.getSslValidationDisabled()));
    proxy.setConnectionTimeout(
        Objects.requireNonNullElse(form.getConnectionTimeout(), CONNECTION_TIMEOUT_DEFAULT));
    proxy.setPrivateProxy(Boolean.TRUE.equals(form.getPrivateProxy()));
    proxy.setUsername(form.getUsername());
    this.applyPassword(proxy, form.getPassword());
    checkCredentials(proxy);

    final var saved = this.proxyRepository.saveAndFlush(proxy);
    this.audit(AuditActions.PROXY_CREATE, repoInfo, saved.getUrl());

    return this.proxyMapper.toProxyItem(saved);
  }

  private int nextPriority(final UUID repoId) {

    return this.proxyRepository.findAllByRepoIdOrderByPriority(repoId).stream()
            .mapToInt(Proxy::getPriority)
            .max()
            .orElse(-1)
        + 1;
  }

  /** The ids of every upstream of the repository, first is asked first. */
  @Transactional
  public void updatePriorities(final RepoInfo repoInfo, final List<UUID> orderedProxyIds) {

    final var proxies =
        this.proxyRepository.findAllByRepoIdOrderByPriority(repoInfo.getId()).stream()
            .collect(Collectors.toMap(Proxy::getId, Function.identity()));

    if (orderedProxyIds.size() != proxies.size()
        || !proxies.keySet().equals(new HashSet<>(orderedProxyIds))) {
      throw new ItemNotFoundException(ErrorConstants.PROXY_NOT_FOUND);
    }

    proxies.forEach((id, proxy) -> proxy.setPriority(orderedProxyIds.indexOf(id)));

    this.auditEventService.record(
        AuditActions.PROXY_REORDER, AuditTarget.repo(repoInfo.getId(), repoInfo.getName()));
  }

  public Page<ProxyItem> list(final UUID repoId, final Pageable pageable) {
    return this.proxyRepository
        .findAllByRepoId(repoId, pageable)
        .map(this.proxyMapper::toProxyItem);
  }

  public ProxyItem get(final UUID repoId, final UUID proxyId) {
    return this.proxyMapper.toProxyItem(this.requireProxy(repoId, proxyId));
  }

  /** Changes the fields that were sent; an absent or blank password leaves the stored one. */
  @Transactional
  public ProxyItem update(final RepoInfo repoInfo, final UUID proxyId, final ProxyUpdateForm form) {

    final var proxy = this.requireProxy(repoInfo.getId(), proxyId);

    setIfPresent(form.getActive(), proxy::setActive);
    setIfPresent(form.getSslValidationDisabled(), proxy::setSslValidationDisabled);
    setIfPresent(form.getConnectionTimeout(), proxy::setConnectionTimeout);
    setIfPresent(form.getPrivateProxy(), proxy::setPrivateProxy);
    setIfPresent(form.getUsername(), proxy::setUsername);
    this.applyPassword(proxy, form.getPassword());
    checkCredentials(proxy);

    this.auditEventService.record(
        AuditActions.PROXY_UPDATE,
        target(repoInfo, proxy.getUrl()),
        Map.of(AuditDetailKeys.STATUS, proxy.isActive() ? "active" : "inactive"));

    return this.proxyMapper.toProxyItem(proxy);
  }

  @Transactional
  public void delete(final RepoInfo repoInfo, final UUID proxyId) {

    final var proxy = this.requireProxy(repoInfo.getId(), proxyId);

    this.proxyRepository.delete(proxy);
    this.audit(AuditActions.PROXY_DELETE, repoInfo, proxy.getUrl());
  }

  /** The active upstreams with their credentials decrypted, first is asked first. */
  public List<Upstream> findActiveUpstreams(final UUID repoId) {

    return this.proxyRepository.findAllByRepoIdAndActiveTrueOrderByPriority(repoId).stream()
        .map(this::toUpstream)
        .toList();
  }

  private Upstream toUpstream(final Proxy proxy) {

    return new Upstream(
        proxy.getUrl(),
        proxy.isSslValidationDisabled(),
        Duration.ofMillis(proxy.getConnectionTimeout()),
        this.credentialsOf(proxy));
  }

  private Upstream.@Nullable Credentials credentialsOf(final Proxy proxy) {

    final var username = proxy.getUsername();

    if (!proxy.isPrivateProxy() || username == null) {
      return null;
    }

    final var password = this.secretCipherService.decrypt(proxy.getPassword());

    return password == null ? null : new Upstream.Credentials(username, password);
  }

  private void applyPassword(final Proxy proxy, final @Nullable String password) {

    if (password == null || password.isBlank()) {
      return;
    }

    if (!this.secretCipherService.hasKey(SecretCipherService.PROXY_KEY_ID)) {
      throw new BadRequestException(ErrorConstants.PROXY_ENCRYPT_KEY_NOT_CONFIGURED);
    }

    proxy.setPassword(this.secretCipherService.encrypt(SecretCipherService.PROXY_KEY_ID, password));
  }

  private static void checkCredentials(final Proxy proxy) {

    final var username = proxy.getUsername();
    final var complete = username != null && !username.isBlank() && proxy.getPassword() != null;

    if (proxy.isPrivateProxy() && !complete) {
      throw new BadRequestException(ErrorConstants.PROXY_CREDENTIALS_REQUIRED);
    }
  }

  private static <T> void setIfPresent(final @Nullable T value, final Consumer<T> setter) {
    if (value != null) {
      setter.accept(value);
    }
  }

  private Proxy requireProxy(final UUID repoId, final UUID proxyId) {
    return this.proxyRepository
        .findByIdAndRepoId(proxyId, repoId)
        .orElseThrow(() -> new ItemNotFoundException(ErrorConstants.PROXY_NOT_FOUND));
  }

  private void audit(final String action, final RepoInfo repoInfo, final String url) {
    this.auditEventService.record(action, target(repoInfo, url));
  }

  private static AuditTarget target(final RepoInfo repoInfo, final String url) {
    return AuditTarget.inRepo(AuditTargetTypes.PROXY, url, repoInfo.getId(), repoInfo.getName());
  }
}
