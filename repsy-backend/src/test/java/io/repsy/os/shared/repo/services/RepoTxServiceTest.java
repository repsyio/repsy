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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.core.error_handling.exceptions.ItemNotFoundException;
import io.repsy.os.generated.model.RepoSettingsForm;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.events.PgpKeySourcesChangedEvent;
import io.repsy.os.shared.repo.events.PgpVerifyAllSignaturesToggledEvent;
import io.repsy.os.shared.repo.mappers.RepoMapper;
import io.repsy.os.shared.repo.repositories.RepoRepository;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.repo.dtos.VersionPolicy;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

/**
 * RPS-1134 and RPS-1158, at the unit level: deterministic coverage of the reserved-name rejection
 * and of the unique-index-violation mapping, without needing a real concurrent race against
 * Postgres (that is {@code RepoNameRaceIT}).
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("RepoTxService create/rename")
class RepoTxServiceTest {

  private static final String CONSTRAINT = "ux_repo__name";
  private static final String OTHER_CONSTRAINT = "ux_repo_deploy_token__token";

  @Mock private RepoMapper repoConverter;
  @Mock private RepoRepository repoRepository;
  @Mock private ApplicationEventPublisher eventPublisher;
  @Mock private AuditEventService auditEventService;

  private RepoTxService service;

  @BeforeEach
  void setUp() {
    this.service =
        new RepoTxService(
            this.repoConverter, this.repoRepository, this.eventPublisher, this.auditEventService);
  }

  private static DataIntegrityViolationException uniqueViolation(final String constraintName) {
    final var message =
        "ERROR: duplicate key value violates unique constraint \"" + constraintName + "\"";
    return new DataIntegrityViolationException(
        "could not execute statement", new SQLException(message, "23505"));
  }

  @Nested
  @DisplayName("createRepo")
  class CreateRepo {

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"login", "profile", "users", "not-found", "api"})
    @DisplayName("rejects a reserved name before touching the repository (RPS-1158)")
    void rejectsReservedName(final String name) {
      assertThatThrownBy(
              () -> RepoTxServiceTest.this.service.createRepo(name, RepoType.MAVEN, false, null))
          .isInstanceOf(BadRequestException.class)
          .hasMessage("repoNameReserved");

      verifyNoInteractions(RepoTxServiceTest.this.repoRepository);
    }

    @Test
    @DisplayName(
        "maps a race lost on the ux_repo__name index to 409 repoExists, not the raw violation"
            + " (RPS-1134)")
    void mapsUniqueViolationToRepoExists() {
      when(RepoTxServiceTest.this.repoRepository.existsByName(anyString())).thenReturn(false);
      when(RepoTxServiceTest.this.repoRepository.saveAndFlush(any(Repo.class)))
          .thenThrow(uniqueViolation(CONSTRAINT));

      assertThatThrownBy(
              () ->
                  RepoTxServiceTest.this.service.createRepo(
                      "race-name", RepoType.MAVEN, false, null))
          .isInstanceOf(ItemAlreadyExistException.class)
          .hasMessage("repoExists");
    }

    @Test
    @DisplayName("lets a violation of a different constraint propagate unchanged")
    void rethrowsUnrelatedViolation() {
      when(RepoTxServiceTest.this.repoRepository.existsByName(anyString())).thenReturn(false);
      final var violation = uniqueViolation(OTHER_CONSTRAINT);
      when(RepoTxServiceTest.this.repoRepository.saveAndFlush(any(Repo.class)))
          .thenThrow(violation);

      assertThatThrownBy(
              () -> RepoTxServiceTest.this.service.createRepo("name", RepoType.MAVEN, false, null))
          .isSameAs(violation);
    }
  }

  @Nested
  @DisplayName("renameRepo")
  class RenameRepo {

    @ParameterizedTest(name = "\"{0}\"")
    @ValueSource(strings = {"login", "security", "assets"})
    @DisplayName("rejects a reserved target name before looking up the repo (RPS-1158)")
    void rejectsReservedName(final String name) {
      assertThatThrownBy(
              () -> RepoTxServiceTest.this.service.renameRepo("current", name, RepoType.MAVEN))
          .isInstanceOf(BadRequestException.class)
          .hasMessage("repoNameReserved");

      verifyNoInteractions(RepoTxServiceTest.this.repoRepository);
    }

    @Test
    @DisplayName(
        "maps a race lost on the ux_repo__name index to 409 repoExists, not the raw violation"
            + " (RPS-1134)")
    void mapsUniqueViolationToRepoExists() {
      final var repo = new Repo();
      repo.setName("current");
      repo.setType(RepoType.MAVEN);

      when(RepoTxServiceTest.this.repoRepository.findByNameAndType("current", RepoType.MAVEN))
          .thenReturn(Optional.of(repo));
      when(RepoTxServiceTest.this.repoRepository.existsByName("race-target")).thenReturn(false);
      when(RepoTxServiceTest.this.repoRepository.saveAndFlush(any(Repo.class)))
          .thenThrow(uniqueViolation(CONSTRAINT));

      assertThatThrownBy(
              () ->
                  RepoTxServiceTest.this.service.renameRepo(
                      "current", "race-target", RepoType.MAVEN))
          .isInstanceOf(ItemAlreadyExistException.class)
          .hasMessage("repoExists");

      verify(RepoTxServiceTest.this.repoRepository, never()).save(any(Repo.class));
    }
  }

  /**
   * RPS-1210: {@code releases}/{@code snapshots} only apply where the publish path actually reads
   * them (Maven and NuGet). Deterministic coverage of the rejection, without needing Postgres.
   */
  @Nested
  @DisplayName("updateSettings")
  class UpdateSettings {

    private static Repo repoOfType(final RepoType type) {
      final var repo = new Repo();
      repo.setId(UUID.randomUUID());
      repo.setType(type);
      repo.setPrivateRepo(false);
      repo.setAllowOverride(true);
      repo.setReleases(true);
      repo.setSnapshots(true);
      repo.setSecurityScanEnabled(true);
      return repo;
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"NPM", "PYPI", "DOCKER", "CARGO", "GOLANG", "HELM", "RUBY"})
    @DisplayName("rejects a releases change for a type whose publish path never reads it")
    void rejectsReleasesForUnsupportedType(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));

      final var settings = RepoSettingsForm.builder().releases(false).build();

      final var repoId = repo.getId();

      assertThatThrownBy(() -> RepoTxServiceTest.this.service.updateSettings(repoId, settings))
          .isInstanceOf(BadRequestException.class)
          .hasMessage("releasesSnapshotsUnsupported");

      verify(RepoTxServiceTest.this.repoRepository, never()).save(any(Repo.class));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"NPM", "PYPI", "DOCKER", "CARGO", "GOLANG", "HELM", "RUBY"})
    @DisplayName("rejects a snapshots change for a type whose publish path never reads it")
    void rejectsSnapshotsForUnsupportedType(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));

      final var settings = RepoSettingsForm.builder().snapshots(false).build();

      final var repoId = repo.getId();

      assertThatThrownBy(() -> RepoTxServiceTest.this.service.updateSettings(repoId, settings))
          .isInstanceOf(BadRequestException.class)
          .hasMessage("releasesSnapshotsUnsupported");

      verify(RepoTxServiceTest.this.repoRepository, never()).save(any(Repo.class));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"MAVEN", "NUGET"})
    @DisplayName("applies releases/snapshots for a type whose publish path reads them")
    void appliesReleasesSnapshotsForSupportedType(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));

      final var settings = RepoSettingsForm.builder().releases(false).snapshots(false).build();

      RepoTxServiceTest.this.service.updateSettings(repo.getId(), settings);

      assertThat(repo.getReleases()).isFalse();
      assertThat(repo.getSnapshots()).isFalse();
      verify(RepoTxServiceTest.this.repoRepository).save(repo);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"NPM", "PYPI", "DOCKER", "CARGO", "GOLANG", "HELM", "RUBY"})
    @DisplayName(
        "leaves an unsupported type's other fields alone if only releases/snapshots is set")
    void doesNotTouchOtherFieldsWhenRejected(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));

      final var settings =
          RepoSettingsForm.builder().securityScanEnabled(false).releases(false).build();

      final var repoId = repo.getId();

      assertThatThrownBy(() -> RepoTxServiceTest.this.service.updateSettings(repoId, settings))
          .isInstanceOf(BadRequestException.class);

      assertThat(repo.isSecurityScanEnabled()).isTrue();
      verify(RepoTxServiceTest.this.repoRepository, never()).save(any(Repo.class));
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"NPM", "PYPI", "DOCKER", "CARGO", "GOLANG", "HELM", "RUBY"})
    @DisplayName("an unsupported type still accepts a PUT that leaves releases/snapshots out")
    void appliesOtherFieldsWhenReleasesSnapshotsOmitted(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));

      final var settings = RepoSettingsForm.builder().securityScanEnabled(false).build();

      RepoTxServiceTest.this.service.updateSettings(repo.getId(), settings);

      assertThat(repo.isSecurityScanEnabled()).isFalse();
      verify(RepoTxServiceTest.this.repoRepository).save(repo);
    }

    @Test
    @DisplayName("turns SBOMs off and leaves them on when the field is omitted (RPS-2837)")
    void appliesSbomEnabled() {
      final var repo = repoOfType(RepoType.MAVEN);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().securityScanEnabled(false).build());
      assertThat(repo.isSbomEnabled()).isTrue();

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().sbomEnabled(false).build());
      assertThat(repo.isSbomEnabled()).isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"CARGO", "GOLANG"})
    @DisplayName("ignores allowOverride, without rejecting it, for a type that never replaces")
    void ignoresAllowOverrideForTypesThatNeverReplace(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));

      final var settings =
          RepoSettingsForm.builder().allowOverride(false).securityScanEnabled(false).build();

      RepoTxServiceTest.this.service.updateSettings(repo.getId(), settings);

      assertThat(repo.isAllowOverride()).isTrue();
      assertThat(repo.isSecurityScanEnabled()).isFalse();
      verify(RepoTxServiceTest.this.repoRepository).save(repo);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"MAVEN", "NPM", "PYPI", "DOCKER", "NUGET", "HELM", "RUBY"})
    @DisplayName("applies allowOverride for a type that can replace a version")
    void appliesAllowOverrideForOtherTypes(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().allowOverride(false).build());

      assertThat(repo.isAllowOverride()).isFalse();
    }
  }

  /** RPS-1210: GET must mirror the same scope as the PUT rejection. */
  @Nested
  @DisplayName("getRepoSettings")
  class GetRepoSettings {

    private static Repo repoOfType(final RepoType type) {
      final var repo = new Repo();
      repo.setId(UUID.randomUUID());
      repo.setType(type);
      repo.setPrivateRepo(false);
      repo.setAllowOverride(true);
      repo.setReleases(true);
      repo.setSnapshots(true);
      repo.setSecurityScanEnabled(true);
      return repo;
    }

    private static RepoInfo toRepoInfo(final Repo repo) {
      return RepoInfo.builder()
          .id(repo.getId())
          .name("repo")
          .type(repo.getType())
          .privateRepo(repo.isPrivateRepo())
          .allowOverride(repo.isAllowOverride())
          .releases(repo.getReleases())
          .snapshots(repo.getSnapshots())
          .securityScanEnabled(repo.isSecurityScanEnabled())
          .sbomEnabled(repo.isSbomEnabled())
          .build();
    }

    @Test
    @DisplayName("exposes sbomEnabled (RPS-2837)")
    void exposesSbomEnabled() {
      final var repo = repoOfType(RepoType.PYPI);
      repo.setSbomEnabled(false);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));
      when(RepoTxServiceTest.this.repoConverter.toRepoInfo(repo)).thenReturn(toRepoInfo(repo));

      assertThat(RepoTxServiceTest.this.service.getRepoSettings(repo.getId()).getSbomEnabled())
          .isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"NPM", "PYPI", "DOCKER", "CARGO", "GOLANG", "HELM", "RUBY"})
    @DisplayName("nulls out releases/snapshots for a type whose publish path never reads them")
    void nullsReleasesSnapshotsForUnsupportedType(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));
      when(RepoTxServiceTest.this.repoConverter.toRepoInfo(repo)).thenReturn(toRepoInfo(repo));

      final var settings = RepoTxServiceTest.this.service.getRepoSettings(repo.getId());

      assertThat(settings.getReleases()).isNull();
      assertThat(settings.getSnapshots()).isNull();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"MAVEN", "NUGET"})
    @DisplayName("exposes releases/snapshots for a type whose publish path reads them")
    void exposesReleasesSnapshotsForSupportedType(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));
      when(RepoTxServiceTest.this.repoConverter.toRepoInfo(repo)).thenReturn(toRepoInfo(repo));

      final var settings = RepoTxServiceTest.this.service.getRepoSettings(repo.getId());

      assertThat(settings.getReleases()).isTrue();
      assertThat(settings.getSnapshots()).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"CARGO", "GOLANG"})
    @DisplayName("omits allowOverride for a type that never replaces a version (RPS-1435)")
    void omitsAllowOverrideForTypesThatNeverReplace(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));
      when(RepoTxServiceTest.this.repoConverter.toRepoInfo(repo)).thenReturn(toRepoInfo(repo));

      assertThat(RepoTxServiceTest.this.service.getRepoSettings(repo.getId()).getAllowOverride())
          .isNull();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"MAVEN", "NPM", "PYPI", "DOCKER", "NUGET", "HELM", "RUBY"})
    @DisplayName("exposes allowOverride for a type that can replace a version")
    void exposesAllowOverrideForOtherTypes(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));
      when(RepoTxServiceTest.this.repoConverter.toRepoInfo(repo)).thenReturn(toRepoInfo(repo));

      assertThat(RepoTxServiceTest.this.service.getRepoSettings(repo.getId()).getAllowOverride())
          .isTrue();
    }
  }

  /**
   * RPS-1188 and RPS-1204: the two PGP signature settings only apply to Maven, and are updated and
   * read like the other settings, field by field.
   */
  @Nested
  @DisplayName("PGP signature settings")
  class PgpSettings {

    private static Repo repoOfType(final RepoType type) {
      final var repo = new Repo();
      repo.setId(UUID.randomUUID());
      repo.setType(type);
      repo.setAllowOverride(true);
      repo.setReleases(true);
      repo.setSnapshots(true);
      repo.setSecurityScanEnabled(true);
      return repo;
    }

    private static RepoInfo toRepoInfo(final Repo repo) {
      return RepoInfo.builder()
          .id(repo.getId())
          .name("repo")
          .type(repo.getType())
          .securityScanEnabled(repo.isSecurityScanEnabled())
          .pgpVerifyAllSignaturesEnabled(repo.isPgpVerifyAllSignaturesEnabled())
          .pgpKeyServerLookupEnabled(repo.isPgpKeyServerLookupEnabled())
          .build();
    }

    private Repo storedRepoOfType(final RepoType type) {
      final var repo = repoOfType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));
      return repo;
    }

    @Test
    @DisplayName("a new repo looks the key servers up and verifies only the POM signature")
    void newRepoDefaults() {
      final var repo = new Repo();

      assertThat(repo.isPgpVerifyAllSignaturesEnabled()).isFalse();
      assertThat(repo.isPgpKeyServerLookupEnabled()).isTrue();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"NPM", "PYPI", "DOCKER", "CARGO", "GOLANG", "HELM", "RUBY", "NUGET"})
    @DisplayName("rejects either PGP setting for a repo that is not a Maven one")
    void rejectsPgpSettingsForANonMavenRepo(final RepoType type) {
      final var repo = this.storedRepoOfType(type);

      for (final var settings :
          List.of(
              RepoSettingsForm.builder().pgpVerifyAllSignaturesEnabled(true).build(),
              RepoSettingsForm.builder().pgpKeyServerLookupEnabled(false).build(),
              RepoSettingsForm.builder()
                  .securityScanEnabled(false)
                  .pgpKeyServerLookupEnabled(false)
                  .build())) {
        final var repoId = repo.getId();

        assertThatThrownBy(() -> RepoTxServiceTest.this.service.updateSettings(repoId, settings))
            .isInstanceOf(BadRequestException.class)
            .hasMessage("pgpSettingsUnsupported");
      }

      assertThat(repo.isSecurityScanEnabled()).isTrue();
      assertThat(repo.isPgpKeyServerLookupEnabled()).isTrue();
      verify(RepoTxServiceTest.this.repoRepository, never()).save(any(Repo.class));
    }

    @Test
    @DisplayName("a Maven PUT with only one PGP field changes that field and nothing else")
    void aPartialPutChangesOnlyItsField() {
      final var repo = this.storedRepoOfType(RepoType.MAVEN);

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().pgpKeyServerLookupEnabled(false).build());

      assertThat(repo.isPgpKeyServerLookupEnabled()).isFalse();
      assertThat(repo.isPgpVerifyAllSignaturesEnabled()).isFalse();
      assertThat(repo.isAllowOverride()).isTrue();
      assertThat(repo.getReleases()).isTrue();
      assertThat(repo.isSecurityScanEnabled()).isTrue();

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().pgpVerifyAllSignaturesEnabled(true).build());

      assertThat(repo.isPgpKeyServerLookupEnabled()).isFalse();
      assertThat(repo.isPgpVerifyAllSignaturesEnabled()).isTrue();
    }

    @Test
    @DisplayName("toggling verify-all publishes the event that recomputes the repo (RPS-1316)")
    void togglingVerifyAllPublishesTheRecomputeEvent() {
      final var repo = this.storedRepoOfType(RepoType.MAVEN);

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().pgpVerifyAllSignaturesEnabled(true).build());
      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().pgpVerifyAllSignaturesEnabled(false).build());

      verify(RepoTxServiceTest.this.eventPublisher, times(2))
          .publishEvent(new PgpVerifyAllSignaturesToggledEvent(repo.getId()));
    }

    @Test
    @DisplayName("toggling the key-server lookup publishes the key-sources event (RPS-1334)")
    void togglingTheLookupPublishesTheKeySourcesEvent() {
      final var repo = this.storedRepoOfType(RepoType.MAVEN);

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().pgpKeyServerLookupEnabled(false).build());
      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().pgpKeyServerLookupEnabled(true).build());

      verify(RepoTxServiceTest.this.eventPublisher, times(2))
          .publishEvent(new PgpKeySourcesChangedEvent(repo.getId()));
      verify(RepoTxServiceTest.this.eventPublisher, never())
          .publishEvent(any(PgpVerifyAllSignaturesToggledEvent.class));
    }

    @Test
    @DisplayName("a PUT that leaves the key-server lookup as it is, or out, publishes nothing")
    void anUnchangedLookupPublishesNothing() {
      final var repo = this.storedRepoOfType(RepoType.MAVEN);

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().pgpKeyServerLookupEnabled(true).build());
      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().privateRepo(true).build());

      verify(RepoTxServiceTest.this.eventPublisher, never())
          .publishEvent(any(PgpKeySourcesChangedEvent.class));
    }

    @Test
    @DisplayName("a PUT that leaves verify-all as it is, or out, publishes nothing (RPS-1316)")
    void anUnchangedVerifyAllPublishesNothing() {
      final var repo = this.storedRepoOfType(RepoType.MAVEN);
      repo.setPgpVerifyAllSignaturesEnabled(true);

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().pgpVerifyAllSignaturesEnabled(true).build());
      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(),
          RepoSettingsForm.builder()
              .securityScanEnabled(false)
              .pgpKeyServerLookupEnabled(false)
              .build());

      // The lookup was switched off by the second PUT, which concerns the key sources (RPS-1334),
      // not verify-all.
      verify(RepoTxServiceTest.this.eventPublisher, never())
          .publishEvent(any(PgpVerifyAllSignaturesToggledEvent.class));
      verify(RepoTxServiceTest.this.eventPublisher)
          .publishEvent(new PgpKeySourcesChangedEvent(repo.getId()));
    }

    @Test
    @DisplayName("a PUT that leaves the PGP fields out keeps them, whatever else it changes")
    void anOmittedPgpFieldIsKept() {
      final var repo = this.storedRepoOfType(RepoType.MAVEN);
      repo.setPgpVerifyAllSignaturesEnabled(true);
      repo.setPgpKeyServerLookupEnabled(false);

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().securityScanEnabled(false).build());

      assertThat(repo.isSecurityScanEnabled()).isFalse();
      assertThat(repo.isPgpVerifyAllSignaturesEnabled()).isTrue();
      assertThat(repo.isPgpKeyServerLookupEnabled()).isFalse();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"NPM", "PYPI", "DOCKER", "CARGO", "GOLANG", "HELM", "RUBY", "NUGET"})
    @DisplayName("omits both PGP settings for a repo that is not a Maven one")
    void nullsPgpSettingsForANonMavenRepo(final RepoType type) {
      final var repo = this.storedRepoOfType(type);
      when(RepoTxServiceTest.this.repoConverter.toRepoInfo(repo)).thenReturn(toRepoInfo(repo));

      final var settings = RepoTxServiceTest.this.service.getRepoSettings(repo.getId());

      assertThat(settings.getPgpVerifyAllSignaturesEnabled()).isNull();
      assertThat(settings.getPgpKeyServerLookupEnabled()).isNull();
    }

    @Test
    @DisplayName("exposes both PGP settings of a Maven repo")
    void exposesPgpSettingsOfAMavenRepo() {
      final var repo = this.storedRepoOfType(RepoType.MAVEN);
      repo.setPgpVerifyAllSignaturesEnabled(true);
      repo.setPgpKeyServerLookupEnabled(false);
      when(RepoTxServiceTest.this.repoConverter.toRepoInfo(repo)).thenReturn(toRepoInfo(repo));

      final var settings = RepoTxServiceTest.this.service.getRepoSettings(repo.getId());

      assertThat(settings.getPgpVerifyAllSignaturesEnabled()).isTrue();
      assertThat(settings.getPgpKeyServerLookupEnabled()).isFalse();
    }
  }

  /** RPS-2785: the version policy, its pattern and the Docker exempt tags. */
  @Nested
  @DisplayName("version policy setting")
  class VersionPolicySetting {

    private Repo storedRepoOfType(final RepoType type) {
      final var repo = new Repo();
      repo.setId(UUID.randomUUID());
      repo.setType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));
      return repo;
    }

    private void update(final Repo repo, final RepoSettingsForm form) {
      RepoTxServiceTest.this.service.updateSettings(repo.getId(), form);
    }

    private void assertRefused(final Repo repo, final RepoSettingsForm form, final String code) {
      final var repoId = repo.getId();

      assertThatThrownBy(() -> RepoTxServiceTest.this.service.updateSettings(repoId, form))
          .isInstanceOf(BadRequestException.class)
          .hasMessage(code);
      verify(RepoTxServiceTest.this.repoRepository, never()).save(any(Repo.class));
    }

    @Test
    @DisplayName("a new repo accepts any version")
    void newRepoHasNoPolicy() {
      assertThat(new Repo().getVersionPolicy()).isEqualTo(VersionPolicy.NONE);
    }

    @Test
    @DisplayName("SEMVER is stored without a pattern")
    void semVerIsStored() {
      final var repo = this.storedRepoOfType(RepoType.MAVEN);

      this.update(
          repo,
          RepoSettingsForm.builder()
              .versionPolicy(io.repsy.os.generated.model.VersionPolicy.SEMVER)
              .build());

      assertThat(repo.getVersionPolicy()).isEqualTo(VersionPolicy.SEMVER);
      assertThat(repo.getVersionPattern()).isNull();
    }

    @Test
    @DisplayName("REGEX and CALVER are stored with their pattern")
    void patternPoliciesAreStored() {
      final var maven = this.storedRepoOfType(RepoType.MAVEN);
      final var npm = this.storedRepoOfType(RepoType.NPM);

      this.update(
          maven,
          RepoSettingsForm.builder()
              .versionPolicy(io.repsy.os.generated.model.VersionPolicy.REGEX)
              .versionPattern("[0-9]+\\.[0-9]+")
              .build());
      this.update(
          npm,
          RepoSettingsForm.builder()
              .versionPolicy(io.repsy.os.generated.model.VersionPolicy.CALVER)
              .versionPattern("YYYY.0M.MICRO")
              .build());

      assertThat(maven.getVersionPattern()).isEqualTo("[0-9]+\\.[0-9]+");
      assertThat(npm.getVersionPolicy()).isEqualTo(VersionPolicy.CALVER);
      assertThat(npm.getVersionPattern()).isEqualTo("YYYY.0M.MICRO");
    }

    @Test
    @DisplayName("a pattern policy without a valid pattern is refused")
    void invalidPatternIsRefused() {
      final var repo = this.storedRepoOfType(RepoType.MAVEN);

      this.assertRefused(
          repo,
          RepoSettingsForm.builder()
              .versionPolicy(io.repsy.os.generated.model.VersionPolicy.REGEX)
              .build(),
          "versionPolicyPatternInvalid");
      this.assertRefused(
          repo,
          RepoSettingsForm.builder()
              .versionPolicy(io.repsy.os.generated.model.VersionPolicy.REGEX)
              .versionPattern("(")
              .build(),
          "versionPolicyPatternInvalid");
      this.assertRefused(
          repo,
          RepoSettingsForm.builder()
              .versionPolicy(io.repsy.os.generated.model.VersionPolicy.SEMVER)
              .versionPattern("[0-9]+")
              .build(),
          "versionPolicyPatternInvalid");
    }

    @Test
    @DisplayName("changing the policy without a pattern clears the stored one")
    void changingThePolicyClearsThePattern() {
      final var repo = this.storedRepoOfType(RepoType.MAVEN);
      repo.setVersionPolicy(VersionPolicy.REGEX);
      repo.setVersionPattern("[0-9]+");

      this.update(
          repo,
          RepoSettingsForm.builder()
              .versionPolicy(io.repsy.os.generated.model.VersionPolicy.NONE)
              .build());

      assertThat(repo.getVersionPolicy()).isEqualTo(VersionPolicy.NONE);
      assertThat(repo.getVersionPattern()).isNull();
    }

    @Test
    @DisplayName("a form without the policy keeps the policy and its pattern")
    void absentPolicyKeepsEverything() {
      final var repo = this.storedRepoOfType(RepoType.MAVEN);
      repo.setVersionPolicy(VersionPolicy.REGEX);
      repo.setVersionPattern("[0-9]+");

      this.update(repo, RepoSettingsForm.builder().privateRepo(true).build());

      assertThat(repo.getVersionPolicy()).isEqualTo(VersionPolicy.REGEX);
      assertThat(repo.getVersionPattern()).isEqualTo("[0-9]+");
    }

    @Test
    @DisplayName(
        "a Docker repo stores its exempt tags, an omitted field keeps them, an empty one clears them")
    void dockerExemptTags() {
      final var repo = this.storedRepoOfType(RepoType.DOCKER);

      this.update(
          repo,
          RepoSettingsForm.builder().versionPolicyExemptTags(" latest, stable latest,").build());
      assertThat(repo.getVersionPolicyExemptTags()).isEqualTo("latest,stable");

      this.update(repo, RepoSettingsForm.builder().privateRepo(true).build());
      assertThat(repo.getVersionPolicyExemptTags()).isEqualTo("latest,stable");

      this.update(repo, RepoSettingsForm.builder().versionPolicyExemptTags("").build());
      assertThat(repo.getVersionPolicyExemptTags()).isNull();
    }

    @Test
    @DisplayName("exempt tags are refused for a non-Docker repo, an invalid tag or too many tags")
    void invalidExemptTagsAreRefused() {
      final var npm = this.storedRepoOfType(RepoType.NPM);
      final var docker = this.storedRepoOfType(RepoType.DOCKER);
      final var tooMany =
          String.join(",", java.util.stream.IntStream.range(0, 21).mapToObj(i -> "t" + i).toList());

      this.assertRefused(
          npm,
          RepoSettingsForm.builder().versionPolicyExemptTags("latest").build(),
          "versionPolicyExemptTagsInvalid");
      this.assertRefused(
          docker,
          RepoSettingsForm.builder().versionPolicyExemptTags("ok,-bad").build(),
          "versionPolicyExemptTagsInvalid");
      this.assertRefused(
          docker,
          RepoSettingsForm.builder().versionPolicyExemptTags(tooMany).build(),
          "versionPolicyExemptTagsInvalid");
    }

    @Test
    @DisplayName("the settings show the policy, and the exempt tags for Docker only")
    void settingsShowThePolicy() {
      final var docker = this.storedRepoOfType(RepoType.DOCKER);
      final var npm = this.storedRepoOfType(RepoType.NPM);
      for (final var repo : List.of(docker, npm)) {
        when(RepoTxServiceTest.this.repoConverter.toRepoInfo(repo))
            .thenReturn(
                RepoInfo.builder()
                    .id(repo.getId())
                    .name("repo")
                    .type(repo.getType())
                    .versionPolicy(VersionPolicy.CALVER)
                    .versionPattern("YYYY.0M.MICRO")
                    .versionPolicyExemptTags(List.of("latest"))
                    .build());
      }

      final var dockerSettings = RepoTxServiceTest.this.service.getRepoSettings(docker.getId());
      final var npmSettings = RepoTxServiceTest.this.service.getRepoSettings(npm.getId());

      assertThat(dockerSettings.getVersionPolicy())
          .isEqualTo(io.repsy.os.generated.model.VersionPolicy.CALVER);
      assertThat(dockerSettings.getVersionPattern()).isEqualTo("YYYY.0M.MICRO");
      assertThat(dockerSettings.getVersionPolicyExemptTags()).containsExactly("latest");
      assertThat(npmSettings.getVersionPolicyExemptTags()).isNull();
    }
  }

  /** RPS-2784: the digest-only pull setting applies to Docker only. */
  @Nested
  @DisplayName("Docker digest-only pull setting")
  class DigestOnlyPull {

    private Repo storedRepoOfType(final RepoType type) {
      final var repo = new Repo();
      repo.setId(UUID.randomUUID());
      repo.setType(type);
      when(RepoTxServiceTest.this.repoRepository.findById(repo.getId()))
          .thenReturn(Optional.of(repo));
      return repo;
    }

    private void stubInfo(final Repo repo) {
      when(RepoTxServiceTest.this.repoConverter.toRepoInfo(repo))
          .thenReturn(
              RepoInfo.builder()
                  .id(repo.getId())
                  .name("repo")
                  .type(repo.getType())
                  .digestOnlyPull(repo.isDigestOnlyPull())
                  .build());
    }

    @Test
    @DisplayName("a new repo serves manifests by tag too")
    void newRepoAllowsPullByTag() {
      assertThat(new Repo().isDigestOnlyPull()).isFalse();
    }

    @Test
    @DisplayName("a Docker repo switches it on and saves it")
    void dockerRepoSwitchesItOn() {
      final var repo = this.storedRepoOfType(RepoType.DOCKER);

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().digestOnlyPull(true).build());

      assertThat(repo.isDigestOnlyPull()).isTrue();
      verify(RepoTxServiceTest.this.repoRepository).save(repo);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(
        value = RepoType.class,
        names = {"MAVEN", "NPM", "PYPI", "CARGO", "GOLANG", "HELM", "RUBY", "NUGET"})
    @DisplayName("is rejected for a repo that is not a Docker one")
    void isRejectedForANonDockerRepo(final RepoType type) {
      final var repo = this.storedRepoOfType(type);
      final var repoId = repo.getId();
      final var settings = RepoSettingsForm.builder().digestOnlyPull(true).build();

      assertThatThrownBy(() -> RepoTxServiceTest.this.service.updateSettings(repoId, settings))
          .isInstanceOf(BadRequestException.class)
          .hasMessage("digestOnlyPullUnsupported");

      assertThat(repo.isDigestOnlyPull()).isFalse();
      verify(RepoTxServiceTest.this.repoRepository, never()).save(any(Repo.class));
    }

    @Test
    @DisplayName("a form without it leaves it as it is")
    void absentFieldKeepsTheValue() {
      final var repo = this.storedRepoOfType(RepoType.DOCKER);
      repo.setDigestOnlyPull(true);

      RepoTxServiceTest.this.service.updateSettings(
          repo.getId(), RepoSettingsForm.builder().privateRepo(true).build());

      assertThat(repo.isDigestOnlyPull()).isTrue();
    }

    @Test
    @DisplayName("is read back for a Docker repo")
    void isReadBackForADockerRepo() {
      final var repo = this.storedRepoOfType(RepoType.DOCKER);
      repo.setDigestOnlyPull(true);
      this.stubInfo(repo);

      assertThat(RepoTxServiceTest.this.service.getRepoSettings(repo.getId()).getDigestOnlyPull())
          .isTrue();
    }

    @Test
    @DisplayName("is omitted for a repo that is not a Docker one")
    void isOmittedForANonDockerRepo() {
      final var repo = this.storedRepoOfType(RepoType.NPM);
      this.stubInfo(repo);

      assertThat(RepoTxServiceTest.this.service.getRepoSettings(repo.getId()).getDigestOnlyPull())
          .isNull();
    }
  }

  @Nested
  @DisplayName("repo lookups for the protocol services (RPS-2055)")
  class Lookups {

    @Test
    @DisplayName("requireRepo answers the entity, or repoNotFound")
    void requireRepoById() {
      final var id = UUID.randomUUID();
      final var repo = new Repo();
      when(RepoTxServiceTest.this.repoRepository.findById(id)).thenReturn(Optional.of(repo));

      assertThat(RepoTxServiceTest.this.service.requireRepo(id)).isSameAs(repo);

      final var missing = UUID.randomUUID();
      when(RepoTxServiceTest.this.repoRepository.findById(missing)).thenReturn(Optional.empty());

      assertThatThrownBy(() -> RepoTxServiceTest.this.service.requireRepo(missing))
          .isInstanceOf(ItemNotFoundException.class)
          .hasMessage("repoNotFound");
    }

    @Test
    @DisplayName("requireRepo by name and type answers the entity, or repoNotFound")
    void requireRepoByNameAndType() {
      final var repo = new Repo();
      when(RepoTxServiceTest.this.repoRepository.findByNameAndType("a", RepoType.MAVEN))
          .thenReturn(Optional.of(repo));
      when(RepoTxServiceTest.this.repoRepository.findByNameAndType("b", RepoType.MAVEN))
          .thenReturn(Optional.empty());

      assertThat(RepoTxServiceTest.this.service.requireRepo("a", RepoType.MAVEN)).isSameAs(repo);
      assertThatThrownBy(() -> RepoTxServiceTest.this.service.requireRepo("b", RepoType.MAVEN))
          .isInstanceOf(ItemNotFoundException.class)
          .hasMessage("repoNotFound");
    }

    @Test
    @DisplayName("the total disk usage is 0 when there is no repo")
    void totalDiskUsageOfNothingIsZero() {
      when(RepoTxServiceTest.this.repoRepository.getTotalDiskUsage()).thenReturn(null);

      assertThat(RepoTxServiceTest.this.service.getTotalDiskUsage()).isZero();
    }

    @Test
    @DisplayName("findRepoNames keys the names by id")
    void repoNamesByIds() {
      final var repo = new Repo();
      repo.setId(UUID.randomUUID());
      repo.setName("mvn");
      when(RepoTxServiceTest.this.repoRepository.findAllById(List.of(repo.getId())))
          .thenReturn(List.of(repo));

      assertThat(RepoTxServiceTest.this.service.findRepoNames(List.of(repo.getId())))
          .containsExactly(java.util.Map.entry(repo.getId(), "mvn"));
    }
  }
}
