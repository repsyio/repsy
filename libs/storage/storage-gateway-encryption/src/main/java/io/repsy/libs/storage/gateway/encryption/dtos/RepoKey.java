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
package io.repsy.libs.storage.gateway.encryption.dtos;

import java.util.Arrays;
import java.util.UUID;

/**
 * A plain data key of a repository and its id. The id is written into the header of every object
 * the key encrypts, so the object names the key that reads it. The key bytes are copied in and out
 * and never printed.
 */
public final class RepoKey {

  /** The length of a data key: AES-256. */
  public static final int KEY_LENGTH = 32;

  private final UUID keyId;
  private final byte[] key;

  public RepoKey(final UUID keyId, final byte[] key) {
    if (key.length != KEY_LENGTH) {
      throw new IllegalArgumentException(
          "A repository key is %d bytes, not %d".formatted(KEY_LENGTH, key.length));
    }

    this.keyId = keyId;
    this.key = key.clone();
  }

  public UUID keyId() {
    return this.keyId;
  }

  /** A copy of the key bytes. */
  public byte[] key() {
    return this.key.clone();
  }

  @Override
  public boolean equals(final Object other) {
    return other instanceof final RepoKey that
        && this.keyId.equals(that.keyId)
        && Arrays.equals(this.key, that.key);
  }

  @Override
  public int hashCode() {
    return this.keyId.hashCode();
  }

  @Override
  public String toString() {
    return "RepoKey[keyId=" + this.keyId + "]";
  }
}
