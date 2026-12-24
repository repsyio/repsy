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

import com.google.crypto.tink.subtle.Hkdf;
import io.repsy.os.shared.crypto.CryptoProperties;
import io.repsy.os.shared.crypto.SecretCipherException;
import io.repsy.os.shared.crypto.SecretCipherService;
import io.repsy.os.shared.storage.utils.RecoveryFileUtils;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;
import java.util.Map;

/**
 * A master key held by this process (RPS-2951): from {@code STORAGE_ENCRYPT_KEY}, or from the key
 * file the panel wrote at the first setup. It wraps with AES-256-GCM in the {@link
 * SecretCipherService} format of the {@code storage} key id ({@code v1:storage:<base64>}), the
 * format the data keys of RPS-2950 were written in, so they unwrap unchanged.
 */
public final class LocalKeyWrapper implements KeyWrapper {

  private static final int DERIVED_KEY_LENGTH = 32;

  private final String keyId;
  private final byte[] masterKey;
  private final SecretCipherService cipher;

  public LocalKeyWrapper(final byte[] masterKey) {
    this.keyId = RecoveryFileUtils.keyIdOf(masterKey);
    this.masterKey = masterKey.clone();
    this.cipher =
        new SecretCipherService(
            new CryptoProperties(
                Map.of(
                    SecretCipherService.STORAGE_KEY_ID,
                    Base64.getEncoder().encodeToString(masterKey))));
  }

  @Override
  public String keyId() {
    return this.keyId;
  }

  @Override
  public String wrap(final byte[] dataKey) {
    return this.cipher.encrypt(
        SecretCipherService.STORAGE_KEY_ID, Base64.getEncoder().encodeToString(dataKey));
  }

  @Override
  public byte[] unwrap(final String wrapped) {
    final var base64 = this.cipher.decrypt(wrapped);

    if (base64 == null) {
      throw new SecretCipherException(
          "Decryption error", new IllegalArgumentException("Empty wrapped key"));
    }

    return Base64.getDecoder().decode(base64);
  }

  @Override
  public byte[] deriveKey(final String purpose) {
    try {
      return Hkdf.computeHkdf(
          "HMACSHA256",
          this.masterKey,
          new byte[0],
          purpose.getBytes(StandardCharsets.UTF_8),
          DERIVED_KEY_LENGTH);
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("HKDF-SHA-256 is not available", e);
    }
  }

  @Override
  public String toString() {
    return "LocalKeyWrapper[keyId=" + this.keyId + "]";
  }
}
