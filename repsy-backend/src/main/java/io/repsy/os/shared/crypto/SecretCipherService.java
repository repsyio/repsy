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
package io.repsy.os.shared.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

/**
 * Encrypts small secrets at rest with AES-256-GCM (RPS-2930), in the format of Repsy Cloud's {@code
 * SecretCipherService} (RPS-2390): {@code v1:<keyId>:<base64(iv(12) || ciphertext || tag(16))>}.
 * The AES key of a key id is {@code HKDF-SHA256(secret, salt, info = "repsy/" + keyId)}, so a
 * secret may have any length and two key ids never share a key. Each use has a key id of its own
 * and no fallback: a value is written only with the key of its use, and a stored value names the
 * key that reads it.
 */
@Service
public class SecretCipherService {

  /** The key id of the OIDC client secret of the SSO connection ({@code SSO_ENCRYPT_KEY}). */
  public static final String SSO_KEY_ID = "sso";

  /**
   * The key id of the master key of the storage encryption ({@code STORAGE_ENCRYPT_KEY}), which
   * wraps the data key of every repository (RPS-2950).
   */
  public static final String STORAGE_KEY_ID = "storage";

  /** The key id of the passwords of private upstreams ({@code PROXY_ENCRYPT_KEY}, RPS-2977). */
  public static final String PROXY_KEY_ID = "proxy";

  private static final String PREFIX = "v1:";
  private static final String ALGORITHM = "AES/GCM/NoPadding";
  private static final String HMAC_ALGORITHM = "HmacSHA256";
  private static final String FAILED = "Decryption error";
  private static final int TAG_LENGTH_BIT = 128;
  private static final int IV_LENGTH_BYTE = 12;
  private static final int TAG_LENGTH_BYTE = 16;
  private static final int DERIVED_KEY_LENGTH = 32;
  private static final int MIN_SECRET_BYTES = 16;
  private static final byte[] HKDF_SALT = "repsy-secret-cipher-v1".getBytes(StandardCharsets.UTF_8);
  private static final Pattern KEY_ID = Pattern.compile("[A-Za-z0-9_-]{1,32}");
  private static final SecureRandom SECURE_RANDOM = new SecureRandom();

  private final Map<String, SecretKeySpec> keys = new HashMap<>();

  public SecretCipherService(final CryptoProperties properties) {

    properties
        .keys()
        .forEach(
            (id, base64) -> {
              requireValidId(id);

              if (!base64.isBlank()) {
                this.keys.put(id, deriveKey(decodeSecret(id, base64), id));
              }
            });
  }

  /** Whether the key {@code keyId} is configured. */
  public boolean hasKey(final String keyId) {
    return this.keys.containsKey(keyId);
  }

  /**
   * Encrypts {@code value} with the key {@code keyId}.
   *
   * @throws IllegalStateException when the key is not configured
   */
  public String encrypt(final String keyId, final String value) {

    final var key = this.keys.get(keyId);

    if (key == null) {
      throw new IllegalStateException("The key '%s' is not configured".formatted(keyId));
    }

    try {
      final var iv = new byte[IV_LENGTH_BYTE];
      SECURE_RANDOM.nextBytes(iv);

      final var cipher = Cipher.getInstance(ALGORITHM);
      cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BIT, iv));

      final var encrypted = cipher.doFinal(value.getBytes(StandardCharsets.UTF_8));
      final var payload = ByteBuffer.allocate(iv.length + encrypted.length).put(iv).put(encrypted);

      return PREFIX + keyId + ":" + Base64.getEncoder().encodeToString(payload.array());
    } catch (final GeneralSecurityException e) {
      throw new SecretCipherException("Encryption error", e);
    }
  }

  /** Decrypts a value {@link #encrypt} wrote; {@code null} or blank gives {@code null}. */
  public @Nullable String decrypt(final @Nullable String stored) {

    if (stored == null || stored.isBlank()) {
      return null;
    }

    final var keyEnd = stored.startsWith(PREFIX) ? stored.indexOf(':', PREFIX.length()) : -1;
    final var key = this.keyOf(stored, keyEnd);

    if (key == null) {
      throw new SecretCipherException(
          FAILED, new IllegalArgumentException("Malformed value or unknown key id"));
    }

    try {
      return decryptPayload(key, stored.substring(keyEnd + 1));
    } catch (final GeneralSecurityException | IllegalArgumentException e) {
      throw new SecretCipherException(FAILED, e);
    }
  }

  private @Nullable SecretKeySpec keyOf(final String stored, final int keyEnd) {
    return keyEnd < 0 ? null : this.keys.get(stored.substring(PREFIX.length(), keyEnd));
  }

  private static String decryptPayload(final SecretKeySpec key, final String base64)
      throws GeneralSecurityException {

    final var decoded = Base64.getDecoder().decode(base64);

    if (decoded.length < IV_LENGTH_BYTE + TAG_LENGTH_BYTE) {
      throw new IllegalArgumentException("Malformed value");
    }

    final var cipher = Cipher.getInstance(ALGORITHM);
    cipher.init(
        Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_LENGTH_BIT, decoded, 0, IV_LENGTH_BYTE));

    return new String(
        cipher.doFinal(decoded, IV_LENGTH_BYTE, decoded.length - IV_LENGTH_BYTE),
        StandardCharsets.UTF_8);
  }

  private static void requireValidId(final String id) {

    if (!KEY_ID.matcher(id).matches()) {
      throw new IllegalArgumentException(
          "Invalid repsy.crypto key id '%s': 1 to 32 characters of A-Z a-z 0-9 _ -.".formatted(id));
    }
  }

  private static byte[] decodeSecret(final String id, final String base64) {

    final byte[] bytes;

    try {
      bytes = Base64.getDecoder().decode(base64.strip());
    } catch (final IllegalArgumentException _) {
      throw new IllegalArgumentException(
          "repsy.crypto key '%s' is not valid base64.".formatted(id));
    }

    if (bytes.length < MIN_SECRET_BYTES) {
      throw new IllegalArgumentException(
          "repsy.crypto key '%s' must decode to at least %d bytes."
              .formatted(id, MIN_SECRET_BYTES));
    }

    return bytes;
  }

  private static SecretKeySpec deriveKey(final byte[] secret, final String keyId) {

    return new SecretKeySpec(
        hkdfSha256(secret, HKDF_SALT, ("repsy/" + keyId).getBytes(StandardCharsets.UTF_8)), "AES");
  }

  /**
   * RFC 5869 HKDF with HMAC-SHA-256, 32 bytes long. The salt is public by design (RFC 5869 section
   * 3.1): it separates this use from others, the secret is {@code ikm}.
   */
  static byte[] hkdfSha256(final byte[] ikm, final byte[] salt, final byte[] info) {

    try {
      final var mac = Mac.getInstance(HMAC_ALGORITHM);
      mac.init(new SecretKeySpec(salt, HMAC_ALGORITHM));
      final var prk = mac.doFinal(ikm);

      // One block of HMAC-SHA-256 is the 32 bytes of the key: T(1) = HMAC(PRK, info || 0x01).
      mac.init(new SecretKeySpec(prk, HMAC_ALGORITHM));
      mac.update(info);
      mac.update((byte) 1);

      final var block = mac.doFinal();
      final var out = new byte[DERIVED_KEY_LENGTH];
      System.arraycopy(block, 0, out, 0, DERIVED_KEY_LENGTH);

      return out;
    } catch (final GeneralSecurityException e) {
      throw new IllegalStateException("HKDF failed", e);
    }
  }
}
