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
package io.repsy.os.shared.storage.exceptions;

/**
 * The storage encryption is on but has no master key yet (RPS-2951): an ADMIN has to generate it on
 * the key page and confirm its recovery file first. Nothing is read or written until then; the
 * request is answered 503 {@code storageEncryptionSetupRequired}.
 */
public class StorageEncryptionNotReadyException extends RuntimeException {

  public StorageEncryptionNotReadyException() {
    super(
        "The storage encryption is not set up: an ADMIN has to set up the master key on the key"
            + " page (Security, Storage encryption) and confirm its recovery file");
  }
}
