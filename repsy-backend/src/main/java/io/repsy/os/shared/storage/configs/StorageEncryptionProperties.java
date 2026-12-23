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

import java.nio.file.Path;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The storage encryption (RPS-2950, epic RPS-2948): {@code repsy.storage.encryption.enabled} (env
 * {@code STORAGE_ENCRYPTION_ENABLED}), off by default and always on with the {@code repsy-cloud}
 * storage backend ({@link StorageEncryptionConfig.EnabledCondition}). While on, the content of
 * every object is stored encrypted, whichever storage backend holds it. The master key is {@code
 * repsy.crypto.keys.storage} (env {@code STORAGE_ENCRYPT_KEY}) or, without it, the key file
 * (RPS-2951).
 *
 * @param enabled whether new objects are encrypted and every object is decrypted on read
 * @param keyFile the file the master key generated in the panel is kept in, in the format of the
 *     recovery file (env {@code STORAGE_ENCRYPT_KEY_FILE}); read at startup when {@code
 *     STORAGE_ENCRYPT_KEY} is not set
 */
@ConfigurationProperties(prefix = "repsy.storage.encryption")
public record StorageEncryptionProperties(boolean enabled, @Nullable Path keyFile) {}
