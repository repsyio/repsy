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
package io.repsy.libs.storage.gateway.encryption.keys;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.repsy.libs.storage.gateway.encryption.dtos.RepoKey;
import java.util.HashMap;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

class AbstractRepoKeyProviderTest {

  /** A store that counts its lookups. */
  private static final class CountingProvider extends AbstractRepoKeyProvider {
    final Map<UUID, RepoKey> stored = new HashMap<>();
    final Map<UUID, UUID> currentByRepo = new HashMap<>();
    final AtomicInteger lookups = new AtomicInteger();
    final AtomicInteger creates = new AtomicInteger();

    @Override
    protected Optional<RepoKey> findCurrentKey(final UUID repoId) {
      this.lookups.incrementAndGet();
      return Optional.ofNullable(this.currentByRepo.get(repoId)).map(this.stored::get);
    }

    @Override
    protected Optional<RepoKey> findKey(final UUID keyId) {
      this.lookups.incrementAndGet();
      return Optional.ofNullable(this.stored.get(keyId));
    }

    @Override
    protected RepoKey createKey(final UUID repoId) {
      this.creates.incrementAndGet();
      final var key = new RepoKey(UUID.randomUUID(), new byte[RepoKey.KEY_LENGTH]);
      this.stored.put(key.keyId(), key);
      this.currentByRepo.put(repoId, key.keyId());
      return key;
    }
  }

  @Test
  @DisplayName("Whether a repository has a key is answered without creating one")
  void hasKeyCreatesNothing() {
    final var provider = new CountingProvider();
    final var repoId = UUID.randomUUID();

    assertThat(provider.hasKey(repoId)).isFalse();
    assertThat(provider.creates).hasValue(0);

    provider.getCurrentKey(repoId);

    assertThat(provider.hasKey(repoId)).isTrue();
    assertThat(provider.hasKey(UUID.randomUUID())).isFalse();
  }

  @Test
  @DisplayName("A repository's key is created once and then served from memory")
  void currentKeyIsCreatedOnceAndCached() {
    final var provider = new CountingProvider();
    final var repoId = UUID.randomUUID();

    final var first = provider.getCurrentKey(repoId);
    final var second = provider.getCurrentKey(repoId);

    assertThat(second).isEqualTo(first);
    assertThat(provider.creates).hasValue(1);
    assertThat(provider.lookups).hasValue(1);
    assertThat(provider.getKey(first.keyId())).isEqualTo(first);
    assertThat(provider.lookups).hasValue(1);
  }

  @Test
  @DisplayName("A stored key is found by id once, and an unknown id is refused")
  void keysAreLookedUpById() {
    final var provider = new CountingProvider();
    final var key = new RepoKey(UUID.randomUUID(), new byte[RepoKey.KEY_LENGTH]);
    provider.stored.put(key.keyId(), key);

    assertThat(provider.getKey(key.keyId())).isEqualTo(key);
    assertThat(provider.getKey(key.keyId())).isEqualTo(key);
    assertThat(provider.lookups).hasValue(1);
    final var unknownId = UUID.randomUUID();
    assertThatThrownBy(() -> provider.getKey(unknownId)).isInstanceOf(NoSuchElementException.class);
  }

  @Test
  @DisplayName("A key keeps its bytes private and has the AES-256 length")
  void keyBytesAreCopied() {
    final var bytes = new byte[RepoKey.KEY_LENGTH];
    final var key = new RepoKey(UUID.randomUUID(), bytes);
    bytes[0] = 1;
    key.key()[1] = 1;

    assertThat(key.key()).containsOnly(0);
    assertThat(key.toString()).doesNotContain("[0").contains(key.keyId().toString());
    assertThat(key).isNotEqualTo(new RepoKey(key.keyId(), bytes)).hasSameHashCodeAs(key);
    final var keyId = UUID.randomUUID();
    final var shortKey = new byte[16];
    assertThatThrownBy(() -> new RepoKey(keyId, shortKey))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  @DisplayName("An evicted key is looked up again, a deleted one is no longer served")
  void evictedKeysAreLookedUpAgain() {
    final var provider = new CountingProvider();
    final var repoId = UUID.randomUUID();
    final var first = provider.getCurrentKey(repoId);
    final var second = new RepoKey(UUID.randomUUID(), new byte[RepoKey.KEY_LENGTH]);
    provider.stored.put(second.keyId(), second);
    provider.currentByRepo.put(repoId, second.keyId());

    assertThat(provider.getCurrentKey(repoId)).isEqualTo(first);
    provider.evictCurrentKey(repoId);
    assertThat(provider.getCurrentKey(repoId)).isEqualTo(second);

    provider.stored.remove(first.keyId());
    provider.evictKey(first.keyId());
    final var firstId = first.keyId();
    assertThatThrownBy(() -> provider.getKey(firstId)).isInstanceOf(NoSuchElementException.class);

    provider.evictKey(second.keyId());
    assertThat(provider.getCurrentKey(repoId)).isEqualTo(second);
    assertThat(provider.creates).hasValue(1);
  }
}
