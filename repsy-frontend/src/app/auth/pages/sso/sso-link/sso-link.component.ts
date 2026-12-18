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

import { Component, OnInit } from '@angular/core';
import { Router, RouterLink } from '@angular/router';

import { ToastService } from '../../../../panel/shared/components/toast/toast.service';
import { ERROR_CODES } from '../../../../shared/constants/error-codes';
import { SsoAuthService, SsoCallError } from '../services/sso-auth.service';
import { SsoMessage, ssoMessageOf } from '../utils/sso-messages';

/**
 * `/sso/link` (RPS-2935): the person, now signed in with the password of the existing user, links the SSO identity the
 * `ssoLinkRequired` callback kept, then goes on to the page the sign-in started for. An ADMIN keeps its password; any
 * other user is managed by the connection from then on.
 */
@Component({
  selector: 'app-sso-link',
  imports: [RouterLink],
  templateUrl: './sso-link.component.html',
})
export class SsoLinkComponent implements OnInit {
  message: SsoMessage | null = null;

  constructor(
    private readonly router: Router,
    private readonly ssoAuth: SsoAuthService,
    private readonly toastService: ToastService,
  ) {}

  ngOnInit(): void {
    const token = this.ssoAuth.findLinkToken();
    if (!token) {
      this.message = ssoMessageOf(ERROR_CODES.SSO_LINK_INVALID);
      return;
    }
    this.ssoAuth
      .link(token)
      .then(() => {
        this.toastService.show('Your account is linked to single sign-on', 'success');
        return this.router.navigateByUrl(this.ssoAuth.takeReturnUrl());
      })
      .catch((err: unknown) => {
        this.ssoAuth.clearLinkToken();
        this.message = ssoMessageOf(err instanceof SsoCallError ? err.code : null);
      });
  }
}
