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
import java.util.EnumMap;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;

/**
 * Turns the storage encryption on (RPS-2950): every strategy of the {@link StorageStrategyRegistry}
 * is wrapped in an {@link EncryptedStorageStrategy}. The registry is wrapped wherever it comes
 * from, the file system wiring of this application or a storage plugin ({@code STORAGE_BACKEND}),
 * so the encryption does not depend on the backend. Everything that reads or writes artifact bytes
 * goes through the registry: the file system strategies and those of a storage plugin such as the
 * S3 one (repsy-mono) or the {@code repsy-cloud} one, which turns the encryption on by itself
 * (RPS-2951, {@link StorageEncryptionCondition}).
 */
@Configuration
@Conditional(StorageEncryptionCondition.class)
public class StorageEncryptionConfig {

  @Bean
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
  public static BeanPostProcessor storageEncryptionPostProcessor(
      final ObjectProvider<RepoKeyProvider> repoKeyProvider) {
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
                            : new EncryptedStorageStrategy(strategy, keys)));

        return new StorageStrategyRegistry(encrypted);
      }
    };
  }
}
