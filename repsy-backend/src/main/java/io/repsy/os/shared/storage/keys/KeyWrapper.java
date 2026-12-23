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
package io.repsy.os.shared.storage.keys;

/**
 * Wraps and unwraps the data keys of the repositories with a master key (RPS-2951). The master key
 * itself never leaves the wrapper: {@link LocalKeyWrapper} holds it in memory, and a KMS or Vault
 * implementation would hold only a reference to it. The wrapped form is what {@code
 * repo_storage_key.wrapped_key} stores.
 */
public interface KeyWrapper {

  /**
   * The id of the master key, which is not secret: it is stored with every data key it wraps, shown
   * on the key page and written into the recovery file, so a wrong key is recognised before
   * anything is read with it.
   */
  String keyId();

  /** The data key wrapped by the master key, in a form at most 255 characters long. */
  String wrap(byte[] dataKey);

  /**
   * The data key a {@link #wrap} wrote.
   *
   * @throws io.repsy.os.shared.crypto.SecretCipherException when {@code wrapped} was not wrapped by
   *     this master key, or was changed
   */
  byte[] unwrap(String wrapped);

  /**
   * A 32-byte key for {@code purpose}, derived from the master key with HKDF-SHA-256 (RPS-2971):
   * the same master key and purpose always give the same key, another master key gives another one.
   * The master key itself still never leaves the wrapper.
   */
  byte[] deriveKey(String purpose);
}
