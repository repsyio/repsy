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

import org.springframework.boot.autoconfigure.condition.ConditionOutcome;
import org.springframework.boot.autoconfigure.condition.SpringBootCondition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/**
 * Whether the storage encryption is on (RPS-2951): {@code repsy.storage.encryption.enabled}, or the
 * {@code repsy-cloud} storage backend ({@code STORAGE_BACKEND}), which stores the objects in Repsy
 * Cloud and must never hand it plaintext, whatever {@code STORAGE_ENCRYPTION_ENABLED} says.
 */
public class StorageEncryptionCondition extends SpringBootCondition {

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
