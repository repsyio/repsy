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
package io.repsy.libs.storage.gateway.encryption.exceptions;

import java.io.IOException;

/**
 * An object that cannot be decrypted: it has no valid header, names an unknown algorithm or key, or
 * fails authentication (tampered or truncated). Reading it fails instead of answering bytes the
 * storage could have changed.
 */
public class EncryptedObjectException extends IOException {

  public EncryptedObjectException(final String message) {
    super(message);
  }

  public EncryptedObjectException(final String message, final Throwable cause) {
    super(message, cause);
  }
}
