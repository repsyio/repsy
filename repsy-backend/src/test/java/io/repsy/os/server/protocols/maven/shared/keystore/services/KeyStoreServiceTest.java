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
package io.repsy.os.server.protocols.maven.shared.keystore.services;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.libs.testsupport.pgp.PgpTestKeys;
import io.repsy.os.generated.model.KeyStoreForm;
import io.repsy.os.generated.model.PgpPublicKeyForm;
import io.repsy.os.server.protocols.maven.shared.keystore.entities.AllowedKeyserver;
import io.repsy.os.server.protocols.maven.shared.keystore.entities.KeyStore;
import io.repsy.os.server.protocols.maven.shared.keystore.entities.PgpPublicKey;
import io.repsy.os.server.protocols.maven.shared.keystore.mappers.KeyStoreMapper;
import io.repsy.os.server.protocols.maven.shared.keystore.repositories.AllowedKeyserverRepository;
import io.repsy.os.server.protocols.maven.shared.keystore.repositories.KeyStoreRepository;
import io.repsy.os.server.protocols.maven.shared.keystore.repositories.PgpPublicKeyRepository;
import io.repsy.os.shared.audit.services.AuditEventService;
import io.repsy.os.shared.repo.dtos.RepoInfo;
import io.repsy.os.shared.repo.entities.Repo;
import io.repsy.os.shared.repo.events.PgpKeySourcesChangedEvent;
import io.repsy.os.shared.repo.services.RepoTxService;
import io.repsy.protocols.maven.shared.keystore.dtos.PublicKeySources;
import io.repsy.protocols.maven.shared.keystore.services.PgpVerifierService;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.web.client.RestClient;

/**
 * Every change of where a repo looks for the keys of its signers publishes the event that
 * recomputes {@code signed} (RPS-1334), and one that is refused publishes nothing.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("KeyStoreService key-sources event (RPS-1334)")
class KeyStoreServiceTest {

  private static final PgpTestKeys KEYS = PgpTestKeys.generate();

  @Mock AllowedKeyserverRepository allowedKeyserverRepository;
  @Mock KeyStoreRepository keyStoreRepository;
  @Mock RepoTxService repoTxService;
  @Mock PgpPublicKeyRepository pgpPublicKeyRepository;
  @Mock KeyStoreMapper keyStoreMapper;
  @Mock ApplicationEventPublisher eventPublisher;
  @Mock MavenPgpCaps caps;

  private final PgpVerifierService verifier = new PgpVerifierService(RestClient.create());
  private KeyStoreService service;
  private final UUID repoId = UUID.randomUUID();
  private final RepoInfo repoInfo = RepoInfo.builder().storageKey(this.repoId).name("repo").build();
  private final PgpKeySourcesChangedEvent event = new PgpKeySourcesChangedEvent(this.repoId);

  @BeforeEach
  void setUp() {
    org.mockito.Mockito.lenient().when(this.caps.getMaxPublicKeysPerRepo()).thenReturn(20);
    this.service =
        new KeyStoreService(
            this.allowedKeyserverRepository,
            this.keyStoreRepository,
            this.repoTxService,
            this.pgpPublicKeyRepository,
            this.keyStoreMapper,
            this.eventPublisher,
            this.verifier,
            this.caps,
            mock(AuditEventService.class));
  }

  private PgpPublicKeyForm keyForm() {
    return PgpPublicKeyForm.builder().armoredKey(KEYS.armoredPublicKey()).build();
  }

  @Test
  @DisplayName("registering a public key publishes the event for its repo")
  void registeringAKeyPublishes() {
    when(this.repoTxService.requireRepo(this.repoId)).thenReturn(new Repo());
    when(this.pgpPublicKeyRepository.saveAndFlush(any(PgpPublicKey.class)))
        .thenAnswer(invocation -> invocation.getArgument(0));

    this.service.createPublicKey(this.repoInfo, this.keyForm());

    verify(this.eventPublisher).publishEvent(this.event);
  }

  @Test
  @DisplayName("a public key that is refused publishes nothing")
  void aRefusedKeyPublishesNothing() {
    when(this.pgpPublicKeyRepository.existsByRepoIdAndFingerprint(any(), any())).thenReturn(true);

    final var form = this.keyForm();

    assertThatThrownBy(() -> this.service.createPublicKey(this.repoInfo, form))
        .isInstanceOf(ItemAlreadyExistException.class);

    verify(this.eventPublisher, never()).publishEvent(any(Object.class));
  }

  @Test
  @DisplayName("deleting a public key publishes the event for its repo")
  void deletingAKeyPublishes() {
    final var id = UUID.randomUUID();
    final var stored = new PgpPublicKey();
    stored.setArmoredKey(KEYS.armoredPublicKey());
    stored.setKeyId("0123456789ABCDEF");
    stored.setFingerprint("FINGERPRINT");
    when(this.pgpPublicKeyRepository.findByIdAndRepoId(id, this.repoId))
        .thenReturn(Optional.of(stored));

    this.service.deletePublicKey(this.repoInfo, id);

    verify(this.eventPublisher).publishEvent(this.event);
  }

  @Test
  @DisplayName("deleting a public key drops its parsed form from the verifier cache (RPS-1814)")
  void deletingAKeyEvictsItsParsedForm() {
    final var armored = KEYS.armoredPublicKey();
    final var pom = "<project/>".getBytes(java.nio.charset.StandardCharsets.UTF_8);
    this.verifier.verify(
        new ByteArrayResource(pom),
        new ByteArrayResource(
            KEYS.detachedSignature(pom).getBytes(java.nio.charset.StandardCharsets.UTF_8)),
        new PublicKeySources(List.of(armored), List.of(), false));
    assertThat(this.verifier.parsedRegisteredKeyCount()).isEqualTo(1);

    final var id = UUID.randomUUID();
    final var stored = new PgpPublicKey();
    stored.setArmoredKey(armored);
    stored.setKeyId("0123456789ABCDEF");
    stored.setFingerprint("FINGERPRINT");
    when(this.pgpPublicKeyRepository.findByIdAndRepoId(id, this.repoId))
        .thenReturn(Optional.of(stored));

    this.service.deletePublicKey(this.repoInfo, id);

    assertThat(this.verifier.parsedRegisteredKeyCount()).isZero();
  }

  @Test
  @DisplayName("adding a key-server host publishes the event for its repo")
  void addingAHostPublishes() {
    final var allowed = mock(AllowedKeyserver.class);
    final var allowedId = UUID.randomUUID();
    when(allowed.getHost()).thenReturn("keys.example.org");
    when(allowed.getId()).thenReturn(allowedId);
    when(this.allowedKeyserverRepository.findByIdAndActiveTrue(allowedId))
        .thenReturn(Optional.of(allowed));
    when(this.repoTxService.requireRepo(this.repoId)).thenReturn(new Repo());
    when(this.keyStoreRepository.save(any(KeyStore.class)))
        .thenAnswer(invocation -> invocation.getArgument(0));

    this.service.create(
        this.repoInfo, KeyStoreForm.builder().allowedKeyserverId(allowedId).build());

    verify(this.eventPublisher).publishEvent(this.event);
  }

  @Test
  @DisplayName("removing a key-server host publishes the event for its repo")
  void removingAHostPublishes() {
    final var id = UUID.randomUUID();
    final var allowed = new AllowedKeyserver();
    allowed.setHost("keys.example.org");
    final var keyStore = new KeyStore();
    keyStore.setAllowedKeyserver(allowed);
    when(this.keyStoreRepository.findByIdAndRepoId(id, this.repoId))
        .thenReturn(Optional.of(keyStore));

    this.service.delete(this.repoInfo, id);

    verify(this.eventPublisher).publishEvent(this.event);
  }
}
