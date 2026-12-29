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
package io.repsy.os.shared.repo.services;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.core.web.utils.LikePatterns;
import io.repsy.core.web_error.ConstraintViolations;
import io.repsy.os.generated.model.RepoListInfo;
import io.repsy.os.generated.model.RepoSettingsForm;
import io.repsy.os.generated.model.RepoSettingsInfo;
import io.repsy.os.shared.audit.constants.AuditActions;
import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import io.repsy.os.shared.audit.dtos.AuditTarget;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.constants.ErrorConstants;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.events.PgpKeySourcesChangedEvent;
import io.repsy.os.shared.repo.events.PgpVerifyAllSignaturesToggledEvent;
import io.repsy.os.shared.repo.mappers.RepoMapper;
import io.repsy.os.shared.repo.repositories.RepoRepository;
import io.repsy.os.shared.repo.utils.RepoUtils;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import io.repsy.protocols.shared.utils.VersionPolicyUtils;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Slf4j
@Service
@Transactional(readOnly = true)
@RequiredArgsConstructor
public class RepoTxService {

  /**
   * Repo types whose publish path actually consults the {@code releases}/{@code snapshots} settings
   * (RPS-1210): Maven ({@link
   * io.repsy.os.server.protocols.maven.shared.artifact.services.ArtifactDeploymentService}) and
   * NuGet ({@code NuGetPackageUtils}) gate a version's upload on them. Every other repo type stores
   * and exposes the fields but never reads them, which silently misleads an operator into thinking
   * they restricted publishing when they did not.
   */
  private static final Set<RepoType> RELEASES_SNAPSHOTS_SUPPORTED_TYPES =
      EnumSet.of(RepoType.MAVEN, RepoType.NUGET);

  /**
   * Repo types whose publish path consults {@code allowOverride} (RPS-1435): every type except
   * Cargo and Go, which never replace a published version (a crate version and a module version are
   * immutable). For them the setting is not shown and is ignored on write, so the panel form and
   * clients that send it for every protocol keep working.
   */
  private static final Set<RepoType> OVERRIDE_SUPPORTED_TYPES =
      EnumSet.complementOf(EnumSet.of(RepoType.CARGO, RepoType.GOLANG));

  /**
   * Repo types whose upload path verifies PGP signatures (RPS-1188, RPS-1204): only Maven does. The
   * settings are refused for any other type, like {@code releases}/{@code snapshots} above.
   */
  private static final Set<RepoType> PGP_SETTINGS_SUPPORTED_TYPES = EnumSet.of(RepoType.MAVEN);

  /**
   * Repo types whose manifest pull consults {@code digestOnlyPull} (RPS-2784): only Docker. The
   * setting is refused for any other type, like the PGP settings above.
   */
  private static final Set<RepoType> DIGEST_ONLY_PULL_SUPPORTED_TYPES = EnumSet.of(RepoType.DOCKER);

  /** Repo types whose download falls back to the upstreams of a proxy repository (RPS-2977). */
  private static final Set<RepoType> PROXY_SUPPORTED_TYPES =
      EnumSet.of(
          RepoType.MAVEN,
          RepoType.DOCKER,
          RepoType.NPM,
          RepoType.CARGO,
          RepoType.PYPI,
          RepoType.GOLANG,
          RepoType.HELM,
          RepoType.NUGET,
          RepoType.RUBY);

  /** The most tags a Docker repo may exempt from its version policy (RPS-2785). */
  private static final int MAX_EXEMPT_TAGS = 20;

  /** A Docker tag, the OCI distribution grammar; it never holds the comma the column splits on. */
  private static final Pattern DOCKER_TAG = Pattern.compile("\\w[\\w.-]{0,127}");

  private final RepoMapper repoConverter;
  private final RepoRepository repoRepository;
  private final ApplicationEventPublisher eventPublisher;
  private final AuditEventService auditEventService;

  @Transactional
  public RepoInfo createRepo(
      final String name,
      final RepoType repoType,
      final boolean privateRepo,
      final @Nullable String description) {

    RepoUtils.validateNewRepoName(name);

    this.checkIfRepoExists(name);

    final var repo = new Repo();
    repo.setName(name);
    repo.setPrivateRepo(privateRepo);
    repo.setDescription(description);
    repo.setAllowOverride(true);
    repo.setSnapshots(true);
    repo.setReleases(true);
    repo.setSecurityScanEnabled(true);
    repo.setType(repoType);

    this.saveOrThrowIfNameTaken(repo);

    this.auditEventService.record(
        AuditActions.REPO_CREATE,
        AuditTarget.repo(repo.getId(), name),
        Map.of(
            AuditDetailKeys.REPO_TYPE, repoType.name(), AuditDetailKeys.PRIVATE_REPO, privateRepo));

    return this.mapToRepoInfo(repo);
  }

  public RepoInfo getRepo(final String name, final RepoType type) {
    return this.mapToRepoInfo(
        this.findRepoOrThrowException(this.repoRepository.findByNameAndType(name, type)));
  }

  public RepoInfo getRepo(final UUID repoId) {
    return this.mapToRepoInfo(this.findRepoById(repoId));
  }

  public RepoInfo getRepoByName(final String name) {
    return this.mapToRepoInfo(this.findRepoOrThrowException(this.repoRepository.findByName(name)));
  }

  public Optional<RepoInfo> findRepoByName(final String name) {
    return this.repoRepository.findByName(name).map(this::mapToRepoInfo);
  }

  public Optional<RepoInfo> findRepoByNameAndType(final String name, final RepoType type) {
    return this.repoRepository.findByNameAndType(name, type).map(this::mapToRepoInfo);
  }

  /**
   * The repo entity, for a service that relates its own rows to it.
   *
   * @throws ItemNotFoundException {@code repoNotFound} if there is no such repo
   */
  public Repo requireRepo(final UUID repoId) {
    return this.findRepoById(repoId);
  }

  /**
   * The repo entity of the type with the name.
   *
   * @throws ItemNotFoundException {@code repoNotFound} if there is no such repo
   */
  public Repo requireRepo(final String name, final RepoType type) {
    return this.findRepoOrThrowException(this.repoRepository.findByNameAndType(name, type));
  }

  public boolean repoExists(final UUID repoId) {
    return this.repoRepository.existsById(repoId);
  }

  /** The repos of the type, the newest first. */
  public List<Repo> findReposByType(final RepoType type) {
    return this.repoRepository.findAllByTypeOrderByCreatedAtDescNameAsc(type);
  }

  /** The names of the repos with the ids, keyed by id; an id that is gone is left out. */
  public Map<UUID, String> findRepoNames(final Collection<UUID> repoIds) {
    return this.repoRepository.findAllById(repoIds).stream()
        .collect(Collectors.toMap(Repo::getId, Repo::getName));
  }

  /** The committed {@code pgpVerifyAllSignaturesEnabled} of the repo, empty if it is gone. */
  public Optional<Boolean> findPgpVerifyAllSignaturesEnabled(final UUID repoId) {
    return this.repoRepository.findPgpVerifyAllSignaturesEnabledById(repoId);
  }

  /** The disk usage of every repo together, {@code 0} when there is none. */
  public long getTotalDiskUsage() {
    final var total = this.repoRepository.getTotalDiskUsage();
    return total != null ? total : 0L;
  }

  public long countRepos() {
    return this.repoRepository.count();
  }

  /**
   * Applies the given settings; a field that is null (absent from the request) is left as it is.
   *
   * <p>{@code allowOverride} is ignored for Cargo and Go, which never replace a published version
   * (RPS-1435); it is not rejected, because the panel form sends it for every protocol.
   *
   * @throws BadRequestException {@code releasesSnapshotsUnsupported} if {@code releases} or {@code
   *     snapshots} is present for a repo type whose publish path does not consult them (RPS-1210)
   * @throws BadRequestException {@code pgpSettingsUnsupported} if {@code
   *     pgpVerifyAllSignaturesEnabled} or {@code pgpKeyServerLookupEnabled} is present for a repo
   *     that is not a Maven one (RPS-1188, RPS-1204)
   * @throws BadRequestException {@code digestOnlyPullUnsupported} if {@code digestOnlyPull} is
   *     present for a repo that is not a Docker one (RPS-2784)
   */
  @Transactional
  public void updateSettings(final UUID repoId, final RepoSettingsForm settings) {

    final var repo = this.findRepoById(repoId);

    this.rejectReleasesSnapshotsForUnsupportedType(repo, settings);
    this.rejectPgpSettingsForUnsupportedType(repo, settings);
    this.rejectDigestOnlyPullForUnsupportedType(repo, settings);

    final var before = settingsOf(repo);
    final var verifyAllBefore = repo.isPgpVerifyAllSignaturesEnabled();
    final var keyServerLookupBefore = repo.isPgpKeyServerLookupEnabled();

    applyIfPresent(settings.getPrivateRepo(), repo::setPrivateRepo);
    if (OVERRIDE_SUPPORTED_TYPES.contains(repo.getType())) {
      applyIfPresent(settings.getAllowOverride(), repo::setAllowOverride);
    }
    applyIfPresent(settings.getReleases(), repo::setReleases);
    applyIfPresent(settings.getSnapshots(), repo::setSnapshots);
    applyIfPresent(settings.getSecurityScanEnabled(), repo::setSecurityScanEnabled);
    applyIfPresent(settings.getSbomEnabled(), repo::setSbomEnabled);
    applyIfPresent(
        settings.getPgpVerifyAllSignaturesEnabled(), repo::setPgpVerifyAllSignaturesEnabled);
    applyIfPresent(settings.getPgpKeyServerLookupEnabled(), repo::setPgpKeyServerLookupEnabled);
    applyIfPresent(settings.getDigestOnlyPull(), repo::setDigestOnlyPull);
    applyVersionPolicy(repo, settings);

    this.repoRepository.save(repo);

    this.auditSettingsChange(repo, before);

    // Handled once this transaction has committed: the versions of the repo are recomputed by the
    // new setting in the background, and a rolled back change starts nothing (RPS-1316).
    if (repo.isPgpVerifyAllSignaturesEnabled() != verifyAllBefore) {
      this.eventPublisher.publishEvent(new PgpVerifyAllSignaturesToggledEvent(repo.getId()));
    }

    // Whether a stored signature verifies depends on the key servers being asked too. The listener
    // recomputes only a repo that verifies every signature (RPS-1334).
    if (repo.isPgpKeyServerLookupEnabled() != keyServerLookupBefore) {
      this.eventPublisher.publishEvent(new PgpKeySourcesChangedEvent(repo.getId()));
    }
  }

  private void auditSettingsChange(final Repo repo, final Map<String, @Nullable Object> before) {

    final var changes = changesBetween(before, settingsOf(repo));

    if (!changes.isEmpty()) {
      this.auditEventService.record(
          AuditActions.REPO_SETTINGS_UPDATE,
          AuditTarget.repo(repo.getId(), repo.getName()),
          Map.of(AuditDetailKeys.CHANGES, changes));
    }
  }

  /**
   * @throws BadRequestException {@code proxyUnsupported} when repos of this type have no proxy
   */
  public void requireProxySupport(final RepoType type) {
    if (!PROXY_SUPPORTED_TYPES.contains(type)) {
      throw new BadRequestException(ErrorConstants.PROXY_UNSUPPORTED);
    }
  }

  /** Switches the proxy of a repo; without a proxy there is nothing to cache (RPS-2977). */
  @Transactional
  public void updateProxyEnabled(final UUID repoId, final boolean proxyEnabled) {
    this.changeProxySettings(
        repoId,
        repo -> {
          repo.setProxyEnabled(proxyEnabled);
          repo.setCacheEnabled(proxyEnabled && repo.isCacheEnabled());
        });
  }

  @Transactional
  public void updateCacheEnabled(final UUID repoId, final boolean cacheEnabled) {
    this.changeProxySettings(repoId, repo -> repo.setCacheEnabled(cacheEnabled));
  }

  private void changeProxySettings(final UUID repoId, final Consumer<Repo> change) {

    final var repo = this.findRepoById(repoId);
    this.requireProxySupport(Objects.requireNonNull(repo.getType()));

    final var before = settingsOf(repo);
    change.accept(repo);
    this.repoRepository.save(repo);
    this.auditSettingsChange(repo, before);
  }

  /** Hands {@code value} to {@code setter} unless it is absent from the request. */
  private static void applyIfPresent(
      final @Nullable Boolean value, final Consumer<Boolean> setter) {
    if (value != null) {
      setter.accept(value);
    }
  }

  /**
   * The settings of a repo the audit log compares before and after an update (RPS-2846), by the
   * names the settings form gives them. None of them is a secret.
   */
  private static Map<String, @Nullable Object> settingsOf(final Repo repo) {

    final var settings = new LinkedHashMap<String, @Nullable Object>();
    settings.put("privateRepo", repo.isPrivateRepo());
    settings.put("allowOverride", repo.isAllowOverride());
    settings.put("releases", repo.getReleases());
    settings.put("snapshots", repo.getSnapshots());
    settings.put("securityScanEnabled", repo.isSecurityScanEnabled());
    settings.put("sbomEnabled", repo.isSbomEnabled());
    settings.put("pgpVerifyAllSignaturesEnabled", repo.isPgpVerifyAllSignaturesEnabled());
    settings.put("pgpKeyServerLookupEnabled", repo.isPgpKeyServerLookupEnabled());
    settings.put("digestOnlyPull", repo.isDigestOnlyPull());
    settings.put("proxyEnabled", repo.isProxyEnabled());
    settings.put("cacheEnabled", repo.isCacheEnabled());
    settings.put("versionPolicy", repo.getVersionPolicy().name());
    settings.put("versionPattern", repo.getVersionPattern());
    settings.put("versionPolicyExemptTags", repo.getVersionPolicyExemptTags());
    return settings;
  }

  /** The settings that differ, each as {@code {from, to}}. */
  private static Map<String, Map<String, @Nullable Object>> changesBetween(
      final Map<String, @Nullable Object> before, final Map<String, @Nullable Object> after) {

    final var changes = new LinkedHashMap<String, Map<String, @Nullable Object>>();

    after.forEach(
        (name, value) -> {
          final var previous = before.get(name);

          if (!Objects.equals(previous, value)) {
            final var change = new LinkedHashMap<String, @Nullable Object>();
            change.put(AuditDetailKeys.FROM, previous);
            change.put(AuditDetailKeys.TO, value);
            changes.put(name, change);
          }
        });

    return changes;
  }

  @Transactional
  public void deleteRepo(final UUID repoId) {

    final var repo = this.findRepoById(repoId);

    this.repoRepository.delete(repo);

    this.auditEventService.record(
        AuditActions.REPO_DELETE,
        AuditTarget.repo(repo.getId(), repo.getName()),
        Map.of(AuditDetailKeys.REPO_TYPE, String.valueOf(repo.getType())));
  }

  @Transactional
  public void renameRepo(final String repoName, final String newRepoName, final RepoType repoType) {
    this.rename(repoName, newRepoName, repoType);
  }

  private void rename(final String repoName, final String newRepoName, final RepoType repoType) {

    RepoUtils.validateNewRepoName(newRepoName);

    final var repo =
        this.findRepoOrThrowException(this.repoRepository.findByNameAndType(repoName, repoType));

    this.checkIfRepoExists(newRepoName);

    repo.setName(newRepoName);
    this.saveOrThrowIfNameTaken(repo);
  }

  /**
   * Updates the name and/or description of a repo in one transaction. A field that is {@code null}
   * keeps its current value, and a name equal to the current one is not a rename.
   *
   * @return the repo as it is after the update
   */
  @Transactional
  public RepoListInfo updateRepo(
      final RepoInfo repoInfo,
      final @Nullable String newName,
      final @Nullable String newDescription) {

    if (newName != null && !newName.equals(repoInfo.getName())) {
      this.rename(repoInfo.getName(), newName, repoInfo.getType());

      this.auditEventService.record(
          AuditActions.REPO_RENAME,
          AuditTarget.repo(repoInfo.getId(), newName),
          Map.of(AuditDetailKeys.FROM, repoInfo.getName(), AuditDetailKeys.TO, newName));
    }

    if (newDescription != null) {
      this.changeDescription(repoInfo.getId(), newDescription);

      if (!newDescription.equals(repoInfo.getDescription())) {
        final var change = new LinkedHashMap<String, @Nullable Object>();
        change.put(AuditDetailKeys.FROM, repoInfo.getDescription());
        change.put(AuditDetailKeys.TO, newDescription);

        this.auditEventService.record(
            AuditActions.REPO_UPDATE,
            AuditTarget.repo(repoInfo.getId(), newName == null ? repoInfo.getName() : newName),
            Map.of(AuditDetailKeys.CHANGES, Map.of("description", change)));
      }
    }

    return this.getRepoListInfo(repoInfo.getId());
  }

  @Transactional
  public void updateDescription(final UUID repoId, final @Nullable String description) {
    this.changeDescription(repoId, description);
  }

  private void changeDescription(final UUID repoId, final @Nullable String description) {
    final var repo = this.findRepoById(repoId);
    repo.setDescription(description);
    this.repoRepository.save(repo);
  }

  public RepoSettingsInfo getRepoSettings(final UUID repoId) {
    final var repoInfo = this.getRepo(repoId);
    final var supportsReleasesSnapshots =
        RELEASES_SNAPSHOTS_SUPPORTED_TYPES.contains(repoInfo.getType());
    final var supportsOverride = OVERRIDE_SUPPORTED_TYPES.contains(repoInfo.getType());
    final var supportsPgp = PGP_SETTINGS_SUPPORTED_TYPES.contains(repoInfo.getType());
    return RepoSettingsInfo.builder()
        .privateRepo(repoInfo.isPrivateRepo())
        .releases(supportsReleasesSnapshots ? repoInfo.getReleases() : null)
        .snapshots(supportsReleasesSnapshots ? repoInfo.getSnapshots() : null)
        .allowOverride(supportsOverride ? repoInfo.isAllowOverride() : null)
        .securityScanEnabled(repoInfo.isSecurityScanEnabled())
        .sbomEnabled(repoInfo.isSbomEnabled())
        .pgpVerifyAllSignaturesEnabled(
            supportsPgp ? repoInfo.isPgpVerifyAllSignaturesEnabled() : null)
        .pgpKeyServerLookupEnabled(supportsPgp ? repoInfo.isPgpKeyServerLookupEnabled() : null)
        .digestOnlyPull(digestOnlyPullOf(repoInfo))
        .proxyEnabled(proxySettingOf(repoInfo, repoInfo.isProxyEnabled()))
        .cacheEnabled(proxySettingOf(repoInfo, repoInfo.isCacheEnabled()))
        .versionPolicy(
            io.repsy.os.generated.model.VersionPolicy.fromValue(repoInfo.getVersionPolicy().name()))
        .versionPattern(repoInfo.getVersionPattern())
        .versionPolicyExemptTags(exemptTagsShownFor(repoInfo))
        .build();
  }

  /**
   * One page of the repos of every type, or of one type, whose name contains {@code query}.
   *
   * @param type only repos of this type, all types when null
   * @param query text the name contains, case-insensitive with its {@code %}, {@code _} and {@code
   *     \} taken literally; every repo matches when null or blank
   * @param pageable the page, sorted by properties of {@link Repo}
   */
  public Page<RepoListInfo> listRepos(
      final @Nullable RepoType type, final @Nullable String query, final Pageable pageable) {

    final var pattern = LikePatterns.of("%", query == null ? "" : query.strip(), "%");

    return this.repoRepository.search(type, pattern, pageable).map(this::mapToRepoListInfo);
  }

  /** The number of repos of every type, {@code 0} for a type that has none. */
  public Map<RepoType, Long> getRepoCounts() {
    final var counts = new EnumMap<RepoType, Long>(RepoType.class);

    for (final var type : RepoType.values()) {
      counts.put(type, 0L);
    }

    for (final var row : this.repoRepository.countGroupedByType()) {
      if (row[0] instanceof final RepoType type) {
        counts.put(type, (Long) row[1]);
      }
    }

    return counts;
  }

  public RepoListInfo getRepoListInfo(final UUID repoId) {
    return this.mapToRepoListInfo(this.findRepoById(repoId));
  }

  public List<String> getAllRepoNames() {
    return this.repoRepository.findAllRepoNames();
  }

  /**
   * Adds {@code diskUsageDiff} to the repo's disk usage.
   *
   * @return whether the repo still existed, {@code false} when nothing was updated
   */
  public boolean updateDiskUsage(final UUID repoId, final long diskUsageDiff) {
    return this.repoRepository.updateDiskUsage(repoId, diskUsageDiff) > 0;
  }

  /**
   * Adds {@code diskUsageDiff} to the repo's disk usage in a single statement, unless the usage
   * would drop below zero.
   *
   * @return whether the diff was applied, {@code false} when the repo no longer exists or the diff
   *     does not fit
   */
  public boolean tryAddDiskUsage(final UUID repoId, final long diskUsageDiff) {
    return this.repoRepository.addDiskUsageUnlessNegative(repoId, diskUsageDiff) > 0;
  }

  /**
   * Reads the repo's disk usage and locks its row until the surrounding transaction ends.
   *
   * @return the usage, empty when the repo no longer exists
   */
  public Optional<Long> findDiskUsageForUpdate(final UUID repoId) {
    return this.repoRepository.findDiskUsageByIdForUpdate(repoId);
  }

  private void rejectReleasesSnapshotsForUnsupportedType(
      final Repo repo, final RepoSettingsForm settings) {
    final var touchesReleasesSnapshots =
        settings.getReleases() != null || settings.getSnapshots() != null;
    if (touchesReleasesSnapshots && !RELEASES_SNAPSHOTS_SUPPORTED_TYPES.contains(repo.getType())) {
      throw new BadRequestException(ErrorConstants.RELEASES_SNAPSHOTS_UNSUPPORTED);
    }
  }

  private void rejectPgpSettingsForUnsupportedType(
      final Repo repo, final RepoSettingsForm settings) {
    final var touchesPgp =
        settings.getPgpVerifyAllSignaturesEnabled() != null
            || settings.getPgpKeyServerLookupEnabled() != null;
    if (touchesPgp && !PGP_SETTINGS_SUPPORTED_TYPES.contains(repo.getType())) {
      throw new BadRequestException(ErrorConstants.PGP_SETTINGS_UNSUPPORTED);
    }
  }

  /** The version policy exempt tags of a Docker repo, null for any other type (RPS-2785). */
  private static @Nullable List<String> exemptTagsShownFor(final RepoInfo repoInfo) {
    return repoInfo.getType() == RepoType.DOCKER ? repoInfo.getVersionPolicyExemptTags() : null;
  }

  /** Null, so omitted from the answer, for a repo type that cannot be a proxy. */
  private static @Nullable Boolean proxySettingOf(final RepoInfo repoInfo, final boolean value) {
    return PROXY_SUPPORTED_TYPES.contains(repoInfo.getType()) ? value : null;
  }

  /** The digest-only pull setting of a Docker repo, null for any other type (RPS-2784). */
  private static @Nullable Boolean digestOnlyPullOf(final RepoInfo repoInfo) {
    return DIGEST_ONLY_PULL_SUPPORTED_TYPES.contains(repoInfo.getType())
        ? repoInfo.isDigestOnlyPull()
        : null;
  }

  /**
   * Applies the version policy fields of the form (RPS-2785). Changing the policy without a pattern
   * clears the stored pattern; the resulting policy and pattern must be a valid pair, and exempt
   * tags are Docker only and must be Docker tags.
   *
   * @throws BadRequestException {@code versionPolicyPatternInvalid} or {@code
   *     versionPolicyExemptTagsInvalid}
   */
  private static void applyVersionPolicy(final Repo repo, final RepoSettingsForm settings) {

    final var formPolicy = settings.getVersionPolicy();
    final var policy =
        formPolicy == null ? repo.getVersionPolicy() : VersionPolicy.valueOf(formPolicy.getValue());
    final var pattern = patternAfter(repo, settings, policy);

    if (!VersionPolicyUtils.isValidSetting(policy, pattern)) {
      throw new BadRequestException(ErrorConstants.VERSION_POLICY_PATTERN_INVALID);
    }

    repo.setVersionPolicy(policy);
    repo.setVersionPattern(pattern);

    final var exemptTags = settings.getVersionPolicyExemptTags();

    if (exemptTags != null) {
      repo.setVersionPolicyExemptTags(exemptTagsOf(repo, exemptTags));
    }
  }

  /** The pattern the repo keeps: the form's, none for a changed policy, or the stored one. */
  private static @Nullable String patternAfter(
      final Repo repo, final RepoSettingsForm settings, final VersionPolicy policy) {

    final var formPattern = settings.getVersionPattern();

    if (formPattern != null) {
      return formPattern.isBlank() ? null : formPattern;
    }

    return policy == repo.getVersionPolicy() ? repo.getVersionPattern() : null;
  }

  /** The exempt tags of a Docker repo as stored (comma-separated), or null for none. */
  private static @Nullable String exemptTagsOf(final Repo repo, final String typed) {

    final var tags =
        Arrays.stream(typed.split("[\\s,]+")).filter(tag -> !tag.isEmpty()).distinct().toList();

    final var valid =
        (tags.isEmpty() || repo.getType() == RepoType.DOCKER)
            && tags.size() <= MAX_EXEMPT_TAGS
            && tags.stream().allMatch(tag -> DOCKER_TAG.matcher(tag).matches());

    if (!valid) {
      throw new BadRequestException(ErrorConstants.VERSION_POLICY_EXEMPT_TAGS_INVALID);
    }

    return tags.isEmpty() ? null : String.join(",", tags);
  }

  private void rejectDigestOnlyPullForUnsupportedType(
      final Repo repo, final RepoSettingsForm settings) {
    if (settings.getDigestOnlyPull() != null
        && !DIGEST_ONLY_PULL_SUPPORTED_TYPES.contains(repo.getType())) {
      throw new BadRequestException(ErrorConstants.DIGEST_ONLY_PULL_UNSUPPORTED);
    }
  }

  private Repo findRepoOrThrowException(final Optional<Repo> repoOptional) {
    return repoOptional.orElseThrow(
        () -> new ItemNotFoundException(ProtocolErrorCodes.REPO_NOT_FOUND));
  }

  private Repo findRepoById(final UUID repoId) {
    return this.findRepoOrThrowException(this.repoRepository.findById(repoId));
  }

  private RepoInfo mapToRepoInfo(final Repo repo) {
    return Objects.requireNonNull(this.repoConverter.toRepoInfo(repo));
  }

  private RepoListInfo mapToRepoListInfo(final Repo repo) {
    return Objects.requireNonNull(this.repoConverter.toRepoListInfo(repo));
  }

  private void checkIfRepoExists(final String name) {
    if (this.repoRepository.existsByName(name)) {
      throw new ItemAlreadyExistException(ErrorConstants.REPO_EXISTS);
    }
  }

  /**
   * Saves the repo, flushing so a unique-index violation surfaces here rather than at the
   * transaction's commit. {@link #checkIfRepoExists} is a check-then-write and cannot close a race
   * between two callers choosing the same free name: the loser still reaches the {@code
   * ux_repo__name} index, but gets the specific {@code repoExists} 409 instead of falling through
   * to the generic {@code DataIntegrityViolationException} handling in {@code ProtocolErrorAdvice}
   * (RPS- 1134).
   */
  private void saveOrThrowIfNameTaken(final Repo repo) {
    try {
      this.repoRepository.saveAndFlush(repo);
    } catch (final DataIntegrityViolationException e) {
      if (ConstraintViolations.violatesConstraint(e, "ux_repo__name")) {
        throw new ItemAlreadyExistException(ErrorConstants.REPO_EXISTS);
      }
      throw e;
    }
  }
}
