///
/// Copyright 2026 the original author or authors.
///
/// Licensed under the Apache License, Version 2.0 (the "License");
/// you may not use this file except in compliance with the License.
/// You may obtain a copy of the License at
///
///      https://www.apache.org/licenses/LICENSE-2.0
///
/// Unless required by applicable law or agreed to in writing, software
/// distributed under the License is distributed on an "AS IS" BASIS,
/// WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
/// See the License for the specific language governing permissions and
/// limitations under the License.
///

import { DatePipe } from '@angular/common';
import { HttpContext, HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { firstValueFrom } from 'rxjs';

import { environment } from '../../../../environments/environment';
import { SsoApi, SsoConnectionInfo, SsoProtocol } from '../../../../generated/api';
import { ssoStartUrlOf } from '../../../auth/pages/sso/services/sso-auth.service';
import { ERROR_CODES } from '../../../shared/constants/error-codes';
import { problemCode, problemDetail } from '../../../shared/error-handler/problem.utils';
import { SILENT_ERROR } from '../../../shared/interceptors/error-handler.interceptor';
import { idFactory } from '../../../shared/utils/unique-id';
import { CopyClipboardComponent } from '../../shared/components/copy-clipboard/copy-clipboard.component';
import { DangerModalService } from '../../shared/components/modals/danger-modal/danger-modal.service';
import { RadioGroupComponent, RadioOption } from '../../shared/components/radio-group/radio-group.component';
import { ToastService } from '../../shared/components/toast/toast.service';
import { ToggleComponent } from '../../shared/components/toggle/toggle.component';
import {
  draftOf,
  emptyDraft,
  formOf,
  IdpSource,
  isFreeMailDomain,
  MAX_ALLOWED_DOMAINS,
  normalizeDomain,
  oidcRedirectUriOf,
  SsoConnectionDraft,
} from './utils/sso-connection.utils';

const silent = (): { context: HttpContext } => ({ context: new HttpContext().set(SILENT_ERROR, true) });

/** The message of a refused save, or null for the problem's own detail. */
export function saveErrorOf(code: string | undefined): string | null {
  switch (code) {
    case ERROR_CODES.SSO_ENCRYPT_KEY_NOT_CONFIGURED:
      return 'OpenID Connect needs SSO_ENCRYPT_KEY in the environment of the server, to store the client secret encrypted';
    case ERROR_CODES.SSO_SAML_NOT_CONFIGURED:
      return 'SAML needs SSO_SAML_SP_KEY and SSO_SAML_SP_CERT in the environment of the server';
    default:
      return null;
  }
}

/**
 * The single sign-on of the instance (RPS-2935, the OS counterpart of Repsy Cloud's organization page, RPS-2864),
 * for its ADMINs: the one OIDC or SAML connection with the redirect URI to register at the identity provider, and
 * the e-mail domains whose users may sign in. The client secret never comes back from the API; the page only says
 * whether one is stored.
 */
@Component({
  selector: 'app-sso-settings',
  imports: [CopyClipboardComponent, DatePipe, FormsModule, RadioGroupComponent, ToggleComponent],
  templateUrl: './sso-settings.component.html',
})
export class SsoSettingsComponent implements OnInit {
  readonly id = idFactory('sso-settings');
  readonly maxAllowedDomains = MAX_ALLOWED_DOMAINS;
  readonly redirectUri = oidcRedirectUriOf(environment.apiBaseUrl, window.location.origin);
  /** The sign-in through the connection, to open in a private window: in this one it would replace the session. */
  readonly testSignInUrl = new URL(ssoStartUrlOf(environment.apiBaseUrl), window.location.origin).toString();
  readonly protocols: RadioOption<SsoProtocol>[] = [
    { label: 'OpenID Connect', value: SsoProtocol.Oidc },
    { label: 'SAML 2.0', value: SsoProtocol.Saml },
  ];
  readonly idpSources: RadioOption<IdpSource>[] = [
    { label: 'Metadata URL', value: 'url' },
    { label: 'Enter manually', value: 'manual' },
  ];
  readonly oidc = SsoProtocol.Oidc;

  connection: SsoConnectionInfo | null = null;
  draft: SsoConnectionDraft = emptyDraft();
  newDomain = '';
  isLoading = true;
  hasLoadFailed = false;
  isSaving = false;

  constructor(
    private readonly ssoApi: SsoApi,
    private readonly toastService: ToastService,
    private readonly dangerModalService: DangerModalService,
  ) {}

  /** The allowed domains of the form that are public mail services. */
  get freeMailDomains(): string[] {
    return this.draft.allowedDomains.filter(isFreeMailDomain);
  }

  /** A saved OIDC connection that is on can be tried; the SAML sign-in is RPS-2932. */
  get canTestSignIn(): boolean {
    return !!this.connection?.enabled && this.connection.protocol === SsoProtocol.Oidc;
  }

  get canAddDomain(): boolean {
    const domain = normalizeDomain(this.newDomain);
    return (
      !!domain && !this.draft.allowedDomains.includes(domain) && this.draft.allowedDomains.length < MAX_ALLOWED_DOMAINS
    );
  }

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    firstValueFrom(this.ssoApi.getSsoConnection('body', false, silent()))
      .then((info) => this.show(info))
      .catch((res: HttpErrorResponse) => {
        this.connection = null;
        this.draft = emptyDraft();
        if (problemCode(res) !== ERROR_CODES.SSO_CONNECTION_NOT_FOUND) {
          this.hasLoadFailed = true;
          this.toastService.show('The single sign-on settings could not be loaded', 'error');
        }
      })
      .finally(() => (this.isLoading = false));
  }

  /** Adds the typed domain as a chip; the domains are saved with the rest of the form. */
  addDomain(): void {
    if (!this.canAddDomain) {
      return;
    }
    this.draft.allowedDomains = [...this.draft.allowedDomains, normalizeDomain(this.newDomain)];
    this.newDomain = '';
  }

  removeDomain(domain: string): void {
    this.draft.allowedDomains = this.draft.allowedDomains.filter((allowed) => allowed !== domain);
  }

  isFreeMail(domain: string): boolean {
    return isFreeMailDomain(domain);
  }

  save(): void {
    this.isSaving = true;
    firstValueFrom(this.ssoApi.saveSsoConnection(formOf(this.draft), 'body', false, silent()))
      .then((info) => {
        this.show(info);
        this.toastService.show('Single sign-on saved', 'success');
      })
      .catch((res: HttpErrorResponse) =>
        this.toastService.show(
          saveErrorOf(problemCode(res)) ?? problemDetail(res) ?? 'The single sign-on settings could not be saved',
          'error',
        ),
      )
      .finally(() => (this.isSaving = false));
  }

  removeConnection(): void {
    this.dangerModalService.showWithMessage(
      'Remove the single sign-on of this instance?',
      'Remove',
      'Its allowed domains go with it, and nobody signs in through it any more. Users it created stay, without a ' +
        'password: an ADMIN resets their passwords if they need to sign in.',
      () => {
        firstValueFrom(this.ssoApi.deleteSsoConnection())
          .then(() => {
            this.toastService.show('Single sign-on removed', 'success');
            this.load();
          })
          .catch(() => undefined);
      },
    );
  }

  private show(info: SsoConnectionInfo): void {
    this.connection = info;
    this.draft = draftOf(info);
    this.newDomain = '';
    this.hasLoadFailed = false;
  }
}
