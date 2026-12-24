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
package io.repsy.os.shared.backup.dtos;

import java.time.Instant;

/**
 * A database backup in the backup store (RPS-2971), as its object name describes it.
 *
 * @param name the object name
 * @param createdAt when the backup was taken
 * @param keyId the id of the master key the backup key was derived from
 * @param dialect the database it was taken from: {@code h2} or {@code postgresql}
 * @param size the size of the encrypted object in bytes
 */
public record StoredBackup(
    String name, Instant createdAt, String keyId, String dialect, long size) {}
