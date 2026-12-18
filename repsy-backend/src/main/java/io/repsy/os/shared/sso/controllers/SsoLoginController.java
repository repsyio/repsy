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

import io.repsy.core.web.http.NoStore;
import io.repsy.core.web.http.ResponseEntities;
import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.LoginInfo;
import io.repsy.os.generated.model.SsoLinkForm;
import io.repsy.os.generated.model.SsoSessionForm;
import io.repsy.os.generated.model.SsoStatusInfo;
import io.repsy.os.shared.auth.PanelAuthHelper;
import io.repsy.os.shared.sso.services.SsoLoginService;
import io.repsy.os.shared.sso.services.SsoSessionService;
import io.repsy.os.shared.utils.MultiPortNames;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.io.IOException;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;

/**
 * Sign-in through the instance's SSO connection (RPS-2931). The start and the callback are browser
 * redirects; the hand-off exchange and the link are panel calls.
 */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequestMapping("/api/auth/sso")
@RequiredArgsConstructor
public class SsoLoginController {

  private static final String SAML_METADATA = "application/samlmetadata+xml";

  private final SsoLoginService loginService;
  private final SsoSessionService sessionService;
  private final PanelAuthHelper panelAuth;

  @GetMapping
  public SsoStatusInfo getSsoStatus() {
    return this.loginService.status();
  }

  @GetMapping("/start")
  public void start(
      @RequestParam(required = false) final @Nullable String returnUrl,
      final HttpServletResponse response)
      throws IOException {
    NoStore.apply(response);
    response.sendRedirect(this.loginService.start(baseUrl(), returnUrl).toString());
  }

  @GetMapping(value = "/saml/metadata", produces = SAML_METADATA)
  public ResponseEntity<String> getSamlMetadata() {
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(SAML_METADATA))
        .body(this.loginService.samlMetadata(baseUrl()));
  }

  @PostMapping(value = "/saml/acs", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
  public void acs(
      @RequestParam final MultiValueMap<String, String> form, final HttpServletResponse response)
      throws IOException {
    NoStore.apply(response);
    response.sendRedirect(
        this.loginService
            .acs(form.getFirst("SAMLResponse"), form.getFirst("RelayState"))
            .toString());
  }

  @GetMapping("/oidc/callback")
  public void callback(
      @RequestParam(required = false) final @Nullable String state,
      @RequestParam(required = false) final @Nullable String code,
      @RequestParam(required = false) final @Nullable String error,
      final HttpServletResponse response)
      throws IOException {
    NoStore.apply(response);
    response.sendRedirect(this.loginService.callback(state, code, error).toString());
  }

  @PostMapping("/sessions")
  public LoginInfo createSession(
      @RequestBody @Valid final SsoSessionForm form, final HttpServletResponse response) {
    NoStore.apply(response);
    return this.sessionService.exchange(form.getCode());
  }

  @PostMapping("/links")
  public ResponseEntity<Void> link(
      @RequestHeader(HttpHeaders.AUTHORIZATION) final String authHeader,
      @RequestBody @Valid final SsoLinkForm form) {
    this.sessionService.link(this.panelAuth.authenticate(authHeader).getId(), form.getToken());
    return ResponseEntities.noContent();
  }

  /**
   * The address the browser reached Repsy at (behind a proxy, its X-Forwarded-* headers): the IdP
   * sends the browser back there, and the OIDC token request and the SAML entity id name it.
   */
  private static String baseUrl() {
    return ServletUriComponentsBuilder.fromCurrentContextPath().build().toUriString();
  }
}
