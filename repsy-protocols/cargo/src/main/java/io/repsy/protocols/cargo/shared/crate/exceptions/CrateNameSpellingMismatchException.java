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
package io.repsy.protocols.cargo.shared.crate.exceptions;

import io.repsy.core.error_handling.exceptions.ItemAlreadyExistException;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;

/**
 * A publish that spells the name of an existing crate differently from the crate's first publish
 * (RPS-1721). It carries both spellings, so that the answer cargo prints can name the one to use
 * (RPS-2988).
 */
public class CrateNameSpellingMismatchException extends ItemAlreadyExistException {

  private final String originalName;
  private final String requestedName;

  public CrateNameSpellingMismatchException(final String originalName, final String requestedName) {

    super(ProtocolErrorCodes.CRATE_NAME_SPELLING_MISMATCH);
    this.originalName = originalName;
    this.requestedName = requestedName;
  }

  public String getOriginalName() {
    return this.originalName;
  }

  public String getRequestedName() {
    return this.requestedName;
  }
}
