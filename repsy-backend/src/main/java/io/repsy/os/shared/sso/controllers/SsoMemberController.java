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
package io.repsy.os.shared.sso.controllers;

import static org.springframework.http.HttpHeaders.AUTHORIZATION;

import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.UserResponse;
import io.repsy.os.shared.sso.services.SsoMemberService;
import io.repsy.os.shared.user.contracts.AdminAuthenticator;
import io.repsy.os.shared.utils.MultiPortNames;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Suspends, reactivates and releases the users that the SSO connection manages (RPS-2933), ADMIN
 * only. The routes are actions of a user ({@code /api/users/{userId}/actions/...}); they live in
 * the SSO module because the user module does not depend on it.
 */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequestMapping("/api/users/{userId}/actions")
@RequiredArgsConstructor
public class SsoMemberController {

  private final AdminAuthenticator adminAuthenticator;
  private final SsoMemberService memberService;

  @PostMapping("/suspend")
  public UserResponse suspendUser(
      @RequestHeader(AUTHORIZATION) final String authHeader, @PathVariable final UUID userId) {

    this.adminAuthenticator.authenticateAdmin(authHeader);

    return this.memberService.suspend(userId);
  }

  @PostMapping("/reactivate")
  public UserResponse reactivateUser(
      @RequestHeader(AUTHORIZATION) final String authHeader, @PathVariable final UUID userId) {

    this.adminAuthenticator.authenticateAdmin(authHeader);

    return this.memberService.reactivate(userId);
  }

  @PostMapping("/release")
  public UserResponse releaseUser(
      @RequestHeader(AUTHORIZATION) final String authHeader, @PathVariable final UUID userId) {

    this.adminAuthenticator.authenticateAdmin(authHeader);

    return this.memberService.release(userId);
  }
}
