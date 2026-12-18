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

import io.repsy.core.web.http.ResponseEntities;
import io.repsy.libs.multiport.annotations.RestApiPort;
import io.repsy.os.generated.model.SsoAccessRuleForm;
import io.repsy.os.generated.model.SsoAccessRuleInfo;
import io.repsy.os.generated.model.SsoConnectionForm;
import io.repsy.os.generated.model.SsoConnectionInfo;
import io.repsy.os.shared.auth.PanelAuthHelper;
import io.repsy.os.shared.sso.services.SsoAccessRuleService;
import io.repsy.os.shared.sso.services.SsoConnectionService;
import io.repsy.os.shared.sso.services.SsoSamlMetadataService;
import io.repsy.os.shared.utils.MultiPortNames;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * The single sign-on connection of the instance and its allowed e-mail domains (RPS-2930), the OS
 * counterpart of Repsy Cloud's organization connection. An ADMIN manages it with a login: a
 * personal access token is refused with 403 whatever its scopes, as is a USER.
 */
@RestApiPort(MultiPortNames.PORT_API)
@RestController
@RequiredArgsConstructor
public class SsoConnectionController {

  /** The route of the connection, which is also its {@code Location}. */
  private static final String CONNECTION = "/api/sso/connection";

  /** The access rules of the connection (RPS-2934). */
  private static final String RULES = CONNECTION + "/access-rules";

  private final PanelAuthHelper panelAuth;
  private final SsoConnectionService connectionService;
  private final SsoAccessRuleService accessRuleService;
  private final SsoSamlMetadataService samlMetadataService;

  @GetMapping(CONNECTION)
  public SsoConnectionInfo getSsoConnection(@RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.connectionService.get();
  }

  /** Sets up the connection (201) or changes it (200): one connection per instance. */
  @PutMapping(CONNECTION)
  public ResponseEntity<SsoConnectionInfo> saveSsoConnection(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @Valid @RequestBody final SsoConnectionForm form) {

    this.panelAuth.authenticateAdminLogin(authHeader);
    this.samlMetadataService.complete(form);

    final var result = this.connectionService.save(form);

    return result.created()
        ? ResponseEntities.created(URI.create(CONNECTION), result.info())
        : ResponseEntity.ok(result.info());
  }

  @DeleteMapping(CONNECTION)
  public ResponseEntity<Void> deleteSsoConnection(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    this.connectionService.delete();

    return ResponseEntities.noContent();
  }

  @GetMapping(RULES)
  public List<SsoAccessRuleInfo> listSsoAccessRules(
      @RequestHeader(AUTHORIZATION) final String authHeader) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.accessRuleService.list();
  }

  @PostMapping(RULES)
  public ResponseEntity<SsoAccessRuleInfo> createSsoAccessRule(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @Valid @RequestBody final SsoAccessRuleForm form) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    final var created = this.accessRuleService.create(form);

    return ResponseEntities.created(URI.create(RULES + "/" + created.getId()), created);
  }

  @PutMapping(RULES + "/{ruleId}")
  public SsoAccessRuleInfo updateSsoAccessRule(
      @RequestHeader(AUTHORIZATION) final String authHeader,
      @PathVariable final UUID ruleId,
      @Valid @RequestBody final SsoAccessRuleForm form) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    return this.accessRuleService.update(ruleId, form);
  }

  @DeleteMapping(RULES + "/{ruleId}")
  public ResponseEntity<Void> deleteSsoAccessRule(
      @RequestHeader(AUTHORIZATION) final String authHeader, @PathVariable final UUID ruleId) {

    this.panelAuth.authenticateAdminLogin(authHeader);

    this.accessRuleService.delete(ruleId);

    return ResponseEntities.noContent();
  }
}
