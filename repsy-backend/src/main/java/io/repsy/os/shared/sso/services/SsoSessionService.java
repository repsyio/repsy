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
package io.repsy.os.shared.sso.services;

import io.repsy.core.error_handling.exceptions.BadRequestException;
import io.repsy.os.generated.model.LoginInfo;
import io.repsy.os.shared.auth.services.LoginInfoFactory;
import io.repsy.os.shared.user.services.UserTxService;
import io.repsy.protocols.shared.constants.ProtocolErrorCodes;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Objects;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * The panel's side of an SSO sign-in (RPS-2931): it redeems the hand-off code of a callback and
 * finishes a link request.
 */
@Service
@RequiredArgsConstructor
public class SsoSessionService {

  private final SsoLoginTxService txService;
  private final UserTxService userTxService;
  private final LoginInfoFactory loginInfoFactory;
  private final TransactionOperations transactionOperations;

  /** The tokens of a hand-off code; the code works once and for 60 seconds. */
  public LoginInfo exchange(final String code) {

    final var userId = this.txService.consumeHandoff(code);

    return Objects.requireNonNull(
        this.transactionOperations.execute(
            status -> {
              // As the password login (RPS-1152): a user deleted meanwhile gets no tokens.
              if (!this.userTxService.lockUserExists(userId)) {
                throw new BadRequestException(ProtocolErrorCodes.SSO_HANDOFF_INVALID);
              }

              return this.loginInfoFactory.create(
                  this.userTxService.getUserById(userId),
                  Instant.now().truncatedTo(ChronoUnit.SECONDS));
            }));
  }

  /** Links the SSO identity of a link request to {@code userId}, who has just signed in. */
  public void link(final UUID userId, final String token) {
    this.txService.link(userId, token);
  }
}
