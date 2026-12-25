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
package io.repsy.os.shared.storage.configs;

import io.repsy.libs.storage.core.services.StorageStrategy;
import io.repsy.libs.storage.gateway.encryption.strategies.EncryptedStorageStrategy;
import io.repsy.os.shared.storage.keys.RepoKeyProvider;
import io.repsy.os.shared.storage.services.RepoStorageKeyTxService;
import io.repsy.os.shared.storage.services.StorageMasterKeyService;
import io.repsy.protocols.shared.repo.dtos.RepoType;
import io.repsy.protocols.shared.storage.StorageStrategyRegistry;
import java.time.Duration;
import java.util.EnumMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Turns the storage encryption on (RPS-2950): every strategy of the {@link StorageStrategyRegistry}
 * is wrapped in an {@link EncryptedStorageStrategy}. The registry is wrapped wherever it comes
 * from, the file system wiring of this application or a storage plugin ({@code STORAGE_BACKEND}),
 * so the encryption does not depend on the backend. Everything that reads or writes artifact bytes
 * goes through the registry: the file system strategies and those of a storage plugin such as the
 * S3 one (repsy-mono) or the {@code repsy-cloud} one, which turns the encryption on by itself
 * (RPS-2951, {@link EnabledCondition}).
 */
@Configuration
public class StorageEncryptionConfig {

  /** The property that names the target of the migration to encrypted storage (RPS-2970). */
  public static final String MIGRATION_TARGET_PROPERTY = "repsy.storage.migration.target";

  /**
   * How long the trash of the encrypted storage keeps what a delete removed (RPS-2979): the trash
   * retention of the storage ({@code TRASH_RETENTION}).
   */
  public static final String TRASH_RETENTION = "${os.app.storage.file-system.trash-retention:P7D}";

  /**
   * The repository keys: with the encryption on, and for the migration to encrypted storage
   * (RPS-2970), which encrypts the copies with them while the installation still stores plaintext.
   */
  @Bean
  @Conditional(StorageEncryptionConfig.KeysCondition.class)
  public RepoKeyProvider repoKeyProvider(
      final RepoStorageKeyTxService repoStorageKeyTxService,
      final StorageMasterKeyService storageMasterKeyService) {
    return new RepoKeyProvider(repoStorageKeyTxService, storageMasterKeyService);
  }

  /**
   * Wraps the registry once it is built. The key provider is looked up then, not when this
   * post-processor is created, so it is an ordinary bean with its transactions.
   */
  @Bean
  @Conditional(StorageEncryptionConfig.EnabledCondition.class)
  public static BeanPostProcessor storageEncryptionPostProcessor(
      final ObjectProvider<RepoKeyProvider> repoKeyProvider,
      @Value(TRASH_RETENTION) final Duration trashRetention) {
    return new BeanPostProcessor() {
      @Override
      public Object postProcessAfterInitialization(final Object bean, final String beanName) {
        if (!(bean instanceof final StorageStrategyRegistry registry)) {
          return bean;
        }

        final var keys = repoKeyProvider.getObject();
        final var encrypted = new EnumMap<RepoType, StorageStrategy>(RepoType.class);
        registry
            .asMap()
            .forEach(
                (type, strategy) ->
                    encrypted.put(
                        type,
                        strategy instanceof EncryptedStorageStrategy
                            ? strategy
                            : new EncryptedStorageStrategy(strategy, keys, trashRetention)));

        return new StorageStrategyRegistry(encrypted);
      }
    };
  }

  /**
   * Whether the storage encryption is on (RPS-2951): {@code repsy.storage.encryption.enabled}, or
   * the {@code repsy-cloud} storage backend ({@code STORAGE_BACKEND}), which stores the objects in
   * Repsy Cloud and must never hand it plaintext, whatever {@code STORAGE_ENCRYPTION_ENABLED} says.
   */
  public static class EnabledCondition extends SpringBootCondition {

    /** The storage backend of Repsy Cloud (RPS-2969), which forces the encryption on. */
    public static final String REPSY_CLOUD_BACKEND = "repsy-cloud";

    @Override
    public ConditionOutcome getMatchOutcome(
        final ConditionContext context, final AnnotatedTypeMetadata metadata) {
      final var environment = context.getEnvironment();
      final boolean enabled =
          environment.getProperty("repsy.storage.encryption.enabled", Boolean.class, false);
      final var backend = environment.getProperty("os.app.storage.backend", "file-system");

      if (REPSY_CLOUD_BACKEND.equals(backend)) {
        return ConditionOutcome.match("the repsy-cloud storage backend forces the encryption on");
      }

      return enabled
          ? ConditionOutcome.match("repsy.storage.encryption.enabled is true")
          : ConditionOutcome.noMatch("repsy.storage.encryption.enabled is false");
    }

    /** The same decision from the two settings, for code that is not a condition. */
    public static boolean isOn(final boolean enabled, final String backend) {
      return enabled || REPSY_CLOUD_BACKEND.equals(backend);
    }
  }

  /**
   * Whether the repository keys are needed: the encryption is on, or a migration to encrypted
   * storage is configured ({@code repsy.storage.migration.target}, RPS-2970).
   */
  public static class KeysCondition extends SpringBootCondition {

    @Override
    public ConditionOutcome getMatchOutcome(
        final ConditionContext context, final AnnotatedTypeMetadata metadata) {
      final var target = context.getEnvironment().getProperty(MIGRATION_TARGET_PROPERTY, "");

      if (!target.isBlank()) {
        return ConditionOutcome.match("a storage migration target is configured");
      }

      return new EnabledCondition().getMatchOutcome(context, metadata);
    }
  }
}
