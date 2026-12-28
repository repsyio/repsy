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
package io.repsy.os.shared.audit;

import static org.assertj.core.api.Assertions.assertThat;

import io.repsy.os.shared.audit.constants.AuditDetailKeys;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Pattern;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.util.ClassUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Every panel route that changes something records an audit event (RPS-2846). A handler mapped to
 * POST, PUT, PATCH or DELETE is either in {@link #AUDITED}, with the action it records, or in
 * {@link #NOT_AUDITED}, with the reason it does not. A new handler fails this test until it is put
 * in one of them; a stale entry fails it too, so both lists stay true. {@link #NOT_AUDITED} may
 * only shrink.
 */
@DisplayName("Audit log coverage")
class AuditCoverageTest {

  private static final String VERSION_DELETE =
      "package.version.delete (docker.tag.delete), one per version, from ArtifactVersionDeletedEvent";

  private static final String DOCKER_UNUSED_DELETE = "docker.unused-delete";

  private static final Map<String, String> AUDITED =
      Map.ofEntries(
          Map.entry("AuthController#login", "auth.login"),
          Map.entry("AuthController#refreshToken", "auth.token-refresh (refused only)"),
          Map.entry("AuthController#logout", "auth.logout"),
          Map.entry("ProfileController#updateUsername", "user.username-change"),
          Map.entry("ProfileController#updatePassword", "user.password-change"),
          Map.entry("ProfileController#deleteProfile", "user.delete"),
          Map.entry("CliTokenController#create", "access-token.create"),
          Map.entry("CliTokenController#revokePrevious", "access-token.revoke"),
          Map.entry("PersonalAccessTokenController#create", "access-token.create"),
          Map.entry("PersonalAccessTokenController#revoke", "access-token.revoke"),
          Map.entry("PersonalAccessTokenController#rotate", "access-token.rotate"),
          Map.entry("ConnectorTokenExchangeController#exchange", "connector.authorize"),
          Map.entry("ConnectorTokenController#revokeCurrent", "connector.revoke"),
          Map.entry("ConnectorTokenController#revoke", "connector.revoke"),
          Map.entry("UserController#createUser", "user.create"),
          Map.entry("UserController#updateUser", "user.update"),
          Map.entry("UserController#deleteUser", "user.delete"),
          Map.entry("UserController#resetPassword", "user.password-reset"),
          Map.entry("TeamController#createTeam", "team.create"),
          Map.entry("TeamController#updateTeam", "team.update"),
          Map.entry("TeamController#deleteTeam", "team.delete"),
          Map.entry("TeamController#addTeamMember", "team.member-add"),
          Map.entry("TeamController#removeTeamMember", "team.member-remove"),
          Map.entry("TeamController#grantTeamRepo", "team.repo-grant"),
          Map.entry("TeamController#revokeTeamRepo", "team.repo-revoke"),
          Map.entry("TeamController#grantTeamAllRepos", "team.all-repos-grant"),
          Map.entry("TeamController#revokeTeamAllRepos", "team.all-repos-revoke"),
          Map.entry(
              "SsoConnectionController#saveSsoConnection",
              "sso.connection.create or sso.connection.update"),
          Map.entry("SsoConnectionController#deleteSsoConnection", "sso.connection.delete"),
          Map.entry("SsoConnectionController#createSsoAccessRule", "sso.access-rule.create"),
          Map.entry("SsoConnectionController#updateSsoAccessRule", "sso.access-rule.update"),
          Map.entry("SsoConnectionController#deleteSsoAccessRule", "sso.access-rule.delete"),
          Map.entry("SsoLoginController#link", "sso.identity.link"),
          Map.entry("SsoMemberController#suspendUser", "sso.member.suspend"),
          Map.entry("SsoMemberController#reactivateUser", "sso.member.reactivate"),
          Map.entry("SsoMemberController#releaseUser", "sso.member.release"),
          Map.entry("SsoLoginController#acs", "auth.login"),
          Map.entry("StorageEncryptionController#generateStorageMasterKey", "storage-key.create"),
          Map.entry(
              "StorageEncryptionController#confirmStorageRecovery", "storage-key.recovery-confirm"),
          Map.entry(
              "StorageEncryptionController#startStorageKeyRotation", "storage-key.rotation-start"),
          Map.entry("StorageEncryptionController#confirmStorageKeyRotation", "storage-key.rotate"),
          Map.entry(
              "StorageEncryptionController#cancelStorageKeyRotation",
              "storage-key.rotation-cancel"),
          Map.entry("StorageEncryptionController#rekeyRepoStorage", "storage-key.rekey-start"),
          Map.entry("DatabaseBackupController#runDatabaseBackup", "database-backup.start"),
          Map.entry("StorageEncryptionController#startStorageMigration", "storage-migration.start"),
          Map.entry("StorageEncryptionController#stopStorageMigration", "storage-migration.stop"),
          Map.entry("KeyStoreController#create", "key-store.create"),
          Map.entry("KeyStoreController#delete", "key-store.delete"),
          Map.entry("KeyStoreController#createPublicKey", "key-store.public-key-add"),
          Map.entry("KeyStoreController#deletePublicKey", "key-store.public-key-delete"),
          Map.entry("RepoCollectionController#create", "repo.create"),
          Map.entry("ProtocolDeployTokenController#create", "deploy-token.create"),
          Map.entry("ProtocolDeployTokenController#revokeDeployToken", "deploy-token.revoke"),
          Map.entry("ProtocolDeployTokenController#rotateDeployToken", "deploy-token.rotate"),
          Map.entry("ProtocolRepoController#update", "repo.rename, repo.update"),
          Map.entry("ProtocolRepoController#delete", "repo.delete"),
          Map.entry("ProtocolRepoController#updateRepoSettings", "repo.settings-update"),
          Map.entry("ProtocolProxyController#updateProxy", "repo.settings-update"),
          Map.entry("ProtocolProxyController#createProxy", "proxy.create"),
          Map.entry("ProtocolProxyController#updatePriorities", "proxy.reorder"),
          Map.entry("ProtocolProxyController#updateProxyEntry", "proxy.update"),
          Map.entry("ProtocolProxyController#deleteProxy", "proxy.delete"),
          Map.entry("ProtocolCacheController#updateCache", "repo.settings-update"),
          Map.entry("ProtocolCacheController#clear", "proxy-cache.clear"),
          Map.entry("RetentionPolicyController#update", "retention-policy.update"),
          Map.entry("RetentionPolicyController#patchStatus", "retention-policy.enable/disable"),
          Map.entry("RetentionPolicyController#run", "retention-policy.run"),
          Map.entry("DockerCleanupPolicyController#update", "cleanup-policy.update"),
          Map.entry("DockerCleanupPolicyController#patchStatus", "cleanup-policy.enable/disable"),
          Map.entry("DockerCleanupPolicyController#run", "cleanup-policy.run"),
          Map.entry("VulnerabilityScanController#triggerScan", "scan.trigger"),
          Map.entry("VulnerabilityScanController#triggerScopedScan", "scan.trigger"),
          Map.entry("NuGetPackageController#deletePackage", VERSION_DELETE),
          Map.entry("NuGetPackageController#deleteVersion", VERSION_DELETE),
          Map.entry("NpmPackageApiController#delete", VERSION_DELETE),
          Map.entry("NpmPackageApiController#deleteVersion", VERSION_DELETE),
          Map.entry("NpmScopeApiController#deletePackage", VERSION_DELETE),
          Map.entry("NpmScopeApiController#deleteVersion", VERSION_DELETE),
          Map.entry("MavenArtifactController#delete", VERSION_DELETE),
          Map.entry("MavenArtifactController#deleteVersion", VERSION_DELETE),
          Map.entry("MavenArtifactController#deleteGroup", VERSION_DELETE),
          Map.entry("CargoCrateController#delete", VERSION_DELETE),
          Map.entry("CargoCrateController#deleteVersion", VERSION_DELETE),
          Map.entry("GoModuleController#delete", VERSION_DELETE),
          Map.entry("GoModuleController#deleteVersion", VERSION_DELETE),
          Map.entry("PypiPackageController#delete", VERSION_DELETE),
          Map.entry("PypiPackageController#deleteVersion", VERSION_DELETE),
          Map.entry("RubyGemApiController#deleteGem", VERSION_DELETE),
          Map.entry("RubyGemApiController#deleteVersion", VERSION_DELETE),
          Map.entry("HelmChartController#deleteAllHelmChartVersions", VERSION_DELETE),
          Map.entry("HelmChartController#deleteHelmChart", VERSION_DELETE),
          Map.entry("DockerImageController#delete", VERSION_DELETE),
          Map.entry("DockerImageController#deleteTag", VERSION_DELETE),
          Map.entry("DockerRepoCleanupController#deleteOrphanLayers", DOCKER_UNUSED_DELETE),
          Map.entry("DockerRepoCleanupController#deleteUntaggedManifests", DOCKER_UNUSED_DELETE));

  private static final Map<String, String> NOT_AUDITED =
      Map.ofEntries(
          Map.entry(
              "SsoLoginController#createSession",
              "the SSO sign-in is auth.login at its callback; this only redeems its hand-off code"),
          Map.entry(
              "ConnectorAuthorizationController#create",
              "stores a one-time code that lives 60 seconds; the token it is exchanged for is"
                  + " recorded as connector.authorize"),
          Map.entry(
              "ProtocolRepoController#createDownloadToken",
              "a short-lived read credential; downloads are not recorded"),
          Map.entry("RetentionPolicyController#preview", "a read: it changes nothing"));

  /** A detail key that names a secret: a value under it would put the secret in the log. */
  private static final Pattern SECRET_LIKE =
      Pattern.compile(
          "(?i)password|secret|hash|salt|credential|otp|privatekey|armored|^token$|^key$");

  @Test
  @DisplayName("every handler that changes something is audited or says why not")
  void everyMutatingHandlerIsListed() throws ClassNotFoundException {

    final var handlers = mutatingHandlers();

    final var unlisted = new TreeSet<>(handlers);
    unlisted.removeAll(AUDITED.keySet());
    unlisted.removeAll(NOT_AUDITED.keySet());

    assertThat(unlisted).as("handlers that are in neither list").isEmpty();
  }

  @Test
  @DisplayName("no entry names a handler that does not exist")
  void noStaleEntries() throws ClassNotFoundException {

    final var handlers = mutatingHandlers();

    final var stale = new TreeSet<String>(AUDITED.keySet());
    stale.addAll(NOT_AUDITED.keySet());
    stale.removeAll(handlers);

    assertThat(stale).as("entries without a handler").isEmpty();
  }

  @Test
  @DisplayName("a handler is in one list only")
  void noHandlerInBothLists() {

    final var both = new TreeSet<>(AUDITED.keySet());
    both.retainAll(NOT_AUDITED.keySet());

    assertThat(both).isEmpty();
  }

  @Test
  @DisplayName("no allowed detail key names a secret")
  void noDetailKeyNamesASecret() {

    final var secretLike =
        AuditDetailKeys.ALL.stream().filter(key -> SECRET_LIKE.matcher(key).find()).toList();

    assertThat(secretLike).isEmpty();
  }

  private static Set<String> mutatingHandlers() throws ClassNotFoundException {

    final var scanner = new ClassPathScanningCandidateComponentProvider(false);
    scanner.addIncludeFilter(new AnnotationTypeFilter(RestController.class));

    final var handlers = new TreeSet<String>();

    for (final var candidate : scanner.findCandidateComponents("io.repsy.os")) {

      final var type =
          ClassUtils.forName(
              Objects.requireNonNull(candidate.getBeanClassName()),
              AuditCoverageTest.class.getClassLoader());

      if (isTestClass(type)) {
        continue;
      }

      for (final var method : type.getDeclaredMethods()) {
        if (isMutating(method)) {
          handlers.add(type.getSimpleName() + "#" + method.getName());
        }
      }
    }

    return handlers;
  }

  /** A controller of the tests themselves (a stub that throws), not a route of the product. */
  private static boolean isTestClass(final Class<?> type) {
    final var source = type.getProtectionDomain().getCodeSource();
    return source != null && source.getLocation().getPath().contains("test-classes");
  }

  private static boolean isMutating(final Method method) {
    return AnnotatedElementUtils.hasAnnotation(method, PostMapping.class)
        || AnnotatedElementUtils.hasAnnotation(method, PutMapping.class)
        || AnnotatedElementUtils.hasAnnotation(method, PatchMapping.class)
        || AnnotatedElementUtils.hasAnnotation(method, DeleteMapping.class);
  }
}
