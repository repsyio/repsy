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

import { CommonModule, NgOptimizedImage } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { ChangeDetectionStrategy, ChangeDetectorRef, Component, OnInit, ViewEncapsulation } from '@angular/core';
import { FormBuilder, FormGroup, ReactiveFormsModule } from '@angular/forms';
import { Router, RouterModule } from '@angular/router';
import { finalize } from 'rxjs';

import { environment } from '../../../../environments/environment';
import { LoginForm } from '../../../../generated/api';
import { ToastService } from '../../../panel/shared/components/toast/toast.service';
import { problemDetail } from '../../../shared/error-handler/problem.utils';
import { idFactory } from '../../../shared/utils/unique-id';
import {
  LOGIN_PASSWORD_MESSAGES,
  LOGIN_USERNAME_MESSAGES,
  loginPasswordValidators,
  loginUsernameValidators,
} from '../../../shared/validators/credentials.validators';
import { RETURN_URL_PARAM, safeReturnUrl } from '../../utils/return-url';
import { AuthService } from '../services/auth.service';
import { SsoAuthService } from '../sso/services/sso-auth.service';

@Component({
  selector: 'app-login',
  templateUrl: './login.component.html',
  styleUrls: ['./login.component.css'],
  imports: [CommonModule, ReactiveFormsModule, RouterModule, NgOptimizedImage],
  changeDetection: ChangeDetectionStrategy.OnPush,
  encapsulation: ViewEncapsulation.None,
})
export class LoginComponent implements OnInit {
  /** Element ids of this instance: see `idFactory`. */
  readonly id = idFactory('login');

  form: FormGroup;
  readonly usernameMessages = LOGIN_USERNAME_MESSAGES;
  readonly passwordMessages = LOGIN_PASSWORD_MESSAGES;
  inputType = 'password';
  visible = false;
  loading = false;
  /** Whether the instance's SSO connection is on (RPS-2935): the form then offers "Sign in with SSO". */
  isSsoEnabled = false;

  images: string[] = ['hipopotam.png'];
  randomImage = '';
  apiBaseUrl: string;

  constructor(
    private readonly router: Router,
    private readonly fb: FormBuilder,
    private readonly authService: AuthService,
    private readonly toastService: ToastService,
    private readonly changeDetector: ChangeDetectorRef,
    private readonly ssoAuth: SsoAuthService,
  ) {}

  ngOnInit(): void {
    this.apiBaseUrl = environment.apiBaseUrl;

    this.setRandomImage();
    this.form = this.fb.group({
      username: ['', loginUsernameValidators()],
      // Only the shape: the complexity rule is for a password that is set, not one that exists (RPS-1308).
      password: ['', loginPasswordValidators()],
    });

    void this.ssoAuth.fetchStatus().then((status) => {
      this.isSsoEnabled = status.enabled;
      this.changeDetector.markForCheck();
    });
  }

  /** Leaves for the identity provider; the page asked for before the form comes back with the session. */
  signInWithSso(): void {
    this.ssoAuth.start(this.returnUrl());
  }

  login(): void {
    this.loading = true;
    this.form.disable();

    const form = this.form.getRawValue() as LoginForm;

    this.authService
      .logIn(form)
      .pipe(
        finalize(() => {
          this.loading = false;
          this.form.enable();
          // The answer is not an event of this OnPush view (nor of the OnPush AuthRedirectComponent above it):
          // mark it here instead of relying on form.enable() to do it as a side effect (RPS-1462).
          this.changeDetector.markForCheck();
        }),
      )
      .subscribe({
        next: () => this.router.navigateByUrl(this.returnUrl()),
        error: (error: HttpErrorResponse) => {
          // errorHandlerInterceptor leaves 401 responses to their callers, so show invalidCredentials here.
          if (error.status === 401) {
            this.toastService.show(problemDetail(error) || 'Username or password is incorrect.', 'error');
          }
        },
      });
  }

  toggleVisibility(): void {
    if (this.visible) {
      this.inputType = 'password';
      this.visible = false;
    } else {
      this.inputType = 'text';
      this.visible = true;
    }
  }

  setRandomImage() {
    const randomIndex = Math.floor(Math.random() * this.images.length);
    this.randomImage = `/assets/images/${this.images[randomIndex]}`;
  }

  // The page the visitor asked for before AuthGuard sent them to the form (RPS-1278), or "/".
  private returnUrl(): string {
    return safeReturnUrl(this.router.parseUrl(this.router.url).queryParams[RETURN_URL_PARAM]) ?? '/';
  }
}
