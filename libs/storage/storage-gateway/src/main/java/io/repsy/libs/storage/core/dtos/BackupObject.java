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
package io.repsy.libs.storage.core.dtos;

import java.time.Instant;

/**
 * An object of a {@link io.repsy.libs.storage.core.contracts.BackupStore} (RPS-2971).
 *
 * @param name the name of the object below the {@code backups/} prefix
 * @param size its size in bytes
 * @param lastModified when the store last wrote it
 */
public record BackupObject(String name, long size, Instant lastModified) {}
