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
package io.repsy.os.server.shared.token.services;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.os.generated.model.DeployTokenForm;
import io.repsy.os.generated.model.TokenInfo;
import io.repsy.os.server.shared.token.dtos.DeployTokenInfo;
import io.repsy.os.server.shared.token.dtos.DeployTokenInfoListItem;
import io.repsy.os.server.shared.token.entities.RepoDeployToken;
import io.repsy.os.server.shared.token.mappers.DeployTokenMapper;
import io.repsy.os.server.shared.token.repositories.RepoDeployTokenRepository;
import io.repsy.os.server.shared.token.utils.TokenUsernameGenerator;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.constants.AuditTargetTypes;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.os.shared.token.utils.TokenFactory;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.token.DeployTokenHash;
import io.repsy.protocols.shared.token.DeployTokenUtils;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class DeployTokenService {

  /** The token info and id of a newly created token. */
  public record NewTokenInfo(TokenInfo tokenInfo, UUID tokenId) {}

  private static final Duration DEFAULT_EXPIRATION_DURATION = Duration.of(365, ChronoUnit.DAYS);

  private final RepoTxService repoTxService;
  private final RepoDeployTokenRepository deployTokenRepository;
  private final DeployTokenMapper deployTokenConverter;
  private final AuditEventService auditEventService;

  public Page<DeployTokenInfoListItem> getDeployTokensByRepoInfo(
      final UUID repoId, final Pageable pageable) {

    return this.deployTokenRepository.findAllByRepoId(repoId, pageable);
  }

  public Optional<DeployTokenInfo> findByTokenAndRepoType(
      final String token, final RepoType repoType) {

    return this.deployTokenRepository
        .findByTokenAndRepoType(DeployTokenHash.hash(token), repoType)
        .map(this.deployTokenConverter::toDeployTokenInfo);
  }

  public Optional<DeployTokenInfo> findByToken(final String token) {

    return this.deployTokenRepository
        .findByToken(DeployTokenHash.hash(token))
        .map(this.deployTokenConverter::toDeployTokenInfo);
  }

  public Optional<DeployTokenInfo> findByRepoIdAndToken(final UUID repoId, final String token) {

    return this.deployTokenRepository
        .findByRepoIdAndToken(repoId, DeployTokenHash.hash(token))
        .map(this.deployTokenConverter::toDeployTokenInfo);
  }

  public Optional<DeployTokenInfo> findByRepoIdAndTokenId(final UUID repoId, final UUID tokenId) {

    return this.deployTokenRepository
        .findByRepoIdAndId(repoId, tokenId)
        .map(this.deployTokenConverter::toDeployTokenInfo);
  }

  @Transactional
  public NewTokenInfo createDeployToken(final UUID repoId, final DeployTokenForm deployTokenForm) {

    final var repo = this.repoTxService.requireRepo(repoId);
    final var now = Instant.now();
    final var generatedToken = TokenFactory.deployToken();
    final var repoDeployToken = this.deployTokenConverter.toDeployToken(deployTokenForm);

    repoDeployToken.setRepo(repo);
    repoDeployToken.setToken(DeployTokenHash.hash(generatedToken));

    if (repoDeployToken.getUsername() == null || repoDeployToken.getUsername().isEmpty()) {
      repoDeployToken.setUsername(TokenUsernameGenerator.deployTokenUsername());
    }

    if (repoDeployToken.getExpirationDate() == null) {
      repoDeployToken.setExpirationDate(now.plus(DEFAULT_EXPIRATION_DURATION));
    } else {
      // Truncated before it is checked, so that what is checked is what is stored.
      final var date = repoDeployToken.getExpirationDate().truncatedTo(ChronoUnit.MICROS);

      if (!date.isAfter(now)) {
        throw new BadRequestException(ProtocolErrorCodes.DEPLOY_TOKEN_EXPIRATION_IN_PAST);
      }

      if (isBeyondMaximumExpiration(date, now)) {
        throw new BadRequestException(ProtocolErrorCodes.DEPLOY_TOKEN_EXPIRATION_TOO_LATE);
      }

      repoDeployToken.setExpirationDate(date);
    }

    final var dayDuration =
        (int) Math.max(Duration.between(now, repoDeployToken.getExpirationDate()).toDays(), 1);

    repoDeployToken.setTokenDurationDay(dayDuration);

    this.deployTokenRepository.save(repoDeployToken);

    this.audit(
        AuditActions.DEPLOY_TOKEN_CREATE,
        repoDeployToken,
        Map.of(
            AuditDetailKeys.PERMISSION,
            permissionOf(repoDeployToken),
            AuditDetailKeys.EXPIRES_AT,
            repoDeployToken.getExpirationDate().toString()));

    final var tokenInfo =
        TokenInfo.builder().token(generatedToken).username(repoDeployToken.getUsername()).build();

    return new NewTokenInfo(tokenInfo, repoDeployToken.getId());
  }

  /**
   * Whether the expiration date falls after the last day the panel offers, which is today plus
   * {@link #DEFAULT_EXPIRATION_DURATION} in UTC. The days are compared, not the instants: the panel
   * sends the chosen day at the current time of day, so an instant comparison would reject its own
   * maximum by a few milliseconds.
   */
  private static boolean isBeyondMaximumExpiration(
      final Instant expirationDate, final Instant now) {

    final var lastDay = now.plus(DEFAULT_EXPIRATION_DURATION).atZone(ZoneOffset.UTC).toLocalDate();

    return expirationDate.atZone(ZoneOffset.UTC).toLocalDate().isAfter(lastDay);
  }

  @Transactional
  public void revokeDeployToken(final UUID repoId, final UUID tokenId) {

    final var repoDeployToken = this.getRepoDeployTokenByRepoAndTokenId(repoId, tokenId);

    this.deployTokenRepository.delete(repoDeployToken);

    this.audit(AuditActions.DEPLOY_TOKEN_REVOKE, repoDeployToken, Map.of());
  }

  @Transactional
  public String rotateDeployToken(final UUID repoId, final UUID tokenId) {

    final var repoDeployToken = this.getRepoDeployTokenByRepoAndTokenId(repoId, tokenId);
    final var newToken = TokenFactory.deployToken();

    if (DeployTokenUtils.isExpired(repoDeployToken.getExpirationDate())) {
      repoDeployToken.setUsername(TokenUsernameGenerator.deployTokenUsername());
      repoDeployToken.setExpirationDate(
          Instant.now().plus(repoDeployToken.getTokenDurationDay(), ChronoUnit.DAYS));
    }

    repoDeployToken.setToken(DeployTokenHash.hash(newToken));

    this.deployTokenRepository.save(repoDeployToken);

    this.audit(AuditActions.DEPLOY_TOKEN_ROTATE, repoDeployToken, Map.of());

    return newToken;
  }

  private static String permissionOf(final RepoDeployToken token) {
    return token.isReadOnly() ? "read" : "write";
  }

  private void audit(
      final String action, final RepoDeployToken token, final Map<String, ?> details) {

    final var repo = token.getRepo();
    final var name =
        token.getName() == null || token.getName().isBlank()
            ? token.getUsername()
            : token.getName();

    this.auditEventService.record(
        action,
        AuditTarget.inRepo(AuditTargetTypes.DEPLOY_TOKEN, name, repo.getId(), repo.getName()),
        details);
  }

  @Transactional
  public void updateLastUsedTime(final UUID tokenId) {

    this.deployTokenRepository.updateLastUsedTime(tokenId, Instant.now());
  }

  private RepoDeployToken getRepoDeployTokenByRepoAndTokenId(
      final UUID repoId, final UUID tokenId) {

    return this.deployTokenRepository
        .findByRepoIdAndId(repoId, tokenId)
        .orElseThrow(() -> new ItemNotFoundException(ProtocolErrorCodes.TOKEN_NOT_FOUND));
  }
}
