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
import org.jspecify.annotations.Nullable;

/**
 * The outcome of one backup run (RPS-2971), kept in memory for the panel.
 *
 * @param at when the run ended
 * @param name the backup it stored, on success
 * @param error why it failed, on failure: never a secret
 */
public record BackupRun(Instant at, @Nullable String name, @Nullable String error) {}
