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

import { HttpErrorResponse } from '@angular/common/http';
import { Component, EventEmitter, Input, OnInit, Output } from '@angular/core';
import { FormBuilder, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import moment from 'moment';
import { finalize } from 'rxjs/operators';

import { AccessTokenCreated, AccessTokenForm, AccessTokensApi, AccessTokenScope } from '../../../../../generated/api';
import { ERROR_CODES } from '../../../../shared/constants/error-codes';
import { problemCode } from '../../../../shared/error-handler/problem.utils';
import { idFactory } from '../../../../shared/utils/unique-id';
import { ProfileService } from '../../../pages/profile/services/profile.service';
import { MAX_ACCESS_TOKEN_NAME_LENGTH } from '../../../pages/settings/access-tokens/access-token-limits';
import { SelectableScope, selectableScopesFor } from '../../../pages/settings/access-tokens/access-token-scopes';
import { ToastService } from '../toast/toast.service';

/**
 * The create form of an access token, shared by the create modal of the profile page and the
 * `/cli/auth` page. It creates the token and hands it over once through `created`.
 */
/** The longest life of a token of a user single sign-on manages (RPS-2933). */
export const SSO_MANAGED_TOKEN_MAX_DAYS = 90;

@Component({
  selector: 'app-access-token-form',
  imports: [ReactiveFormsModule],
  standalone: true,
  templateUrl: './access-token-form.component.html',
})
export class AccessTokenFormComponent implements OnInit {
  /** Element ids of this instance: see `idFactory`. */
  readonly id = idFactory('access-token-form');

  @Input() initialName = '';
  @Input() initialScopes: AccessTokenScope[] = [];
  @Input() submitLabel = 'Create';
  /** When set, creating is blocked and this says why (for example the limit of tokens is reached). */
  @Input() blockedReason: string | null = null;
  @Output() created = new EventEmitter<AccessTokenCreated>();
  @Output() cancelled = new EventEmitter<void>();

  /**
   * The scopes this user can use. It starts with the ones every user can use and gets `repo:manage`
   * once the profile says the user is an administrator, so a failed or slow profile call never shows
   * a scope that cannot work.
   */
  scopeOptions: readonly SelectableScope[] = selectableScopesFor(false);
  loading = false;
  /**
   * The name the server refused because a live token of the user has it (`accessTokenNameInUse`, 409,
   * RPS-2655), or null. The form says so while the name field still holds it; a control error would not
   * do, as enabling the form again after the request clears it.
   */
  private refusedName: string | null = null;
  form: FormGroup;
  selectedScopes = new Set<AccessTokenScope>();
  minDate: string;
  maxDate: string;
  /**
   * Whether the server capped the tokens of this user at 90 days, as it does for a user single sign-on manages
   * (`accessTokenExpirationTooLate` for a date within a year, RPS-2933). The profile does not say it beforehand, so the
   * form learns it from the first refusal, then offers 90 days at most.
   */
  isSsoCapped = false;

  constructor(
    private readonly accessTokensApi: AccessTokensApi,
    private readonly fb: FormBuilder,
    private readonly toastService: ToastService,
    private readonly profileService: ProfileService,
  ) {
    this.form = this.fb.group({
      name: ['', [Validators.required, Validators.maxLength(MAX_ACCESS_TOKEN_NAME_LENGTH)]],
      expirationDate: [null, [Validators.required]],
    });
  }

  ngOnInit(): void {
    const today = moment.utc();
    this.minDate = today.clone().add(1, 'day').format('YYYY-MM-DD');
    this.maxDate = today.clone().add(365, 'days').format('YYYY-MM-DD');
    this.selectedScopes = new Set(this.initialScopes.filter((scope) => this.isOffered(scope)));
    this.form.patchValue({
      name: this.initialName.trim().slice(0, MAX_ACCESS_TOKEN_NAME_LENGTH),
      expirationDate: this.maxDate,
    });
    this.loadScopeOptions();
  }

  private loadScopeOptions(): void {
    this.profileService.get().subscribe({
      next: (profile) => {
        const before = this.scopeOptions;
        this.scopeOptions = selectableScopesFor(profile.role === 'ADMIN');
        // A scope that a link asked for and that has just come on offer is selected as asked.
        for (const scope of this.initialScopes) {
          if (this.isOffered(scope) && !before.some((s) => s.scope === scope)) {
            this.selectedScopes.add(scope);
          }
        }
      },
      error: () => {},
    });
  }

  private isOffered(scope: AccessTokenScope): boolean {
    return this.scopeOptions.some((s) => s.scope === scope);
  }

  isSelected(scope: AccessTokenScope): boolean {
    return this.selectedScopes.has(scope);
  }

  selectScope(scope: AccessTokenScope): void {
    this.selectedScopes.add(scope);
  }

  deselectScope(scope: AccessTokenScope): void {
    this.selectedScopes.delete(scope);
  }

  get expirationInvalid(): boolean {
    const value = this.form.get('expirationDate')?.value;
    return (
      !!value && (!moment.utc(value, 'YYYY-MM-DD', true).isValid() || value < this.minDate || value > this.maxDate)
    );
  }

  get isNameInUse(): boolean {
    return this.refusedName !== null && (this.form.get('name')?.value ?? '').trim() === this.refusedName;
  }

  get canSubmit(): boolean {
    return (
      this.form.valid && this.selectedScopes.size > 0 && !this.expirationInvalid && !this.loading && !this.blockedReason
    );
  }

  submit(): void {
    if (!this.canSubmit) {
      return;
    }
    const payload: AccessTokenForm = {
      name: this.form.value.name.trim(),
      // The generated model types a unique list as a Set, but HttpClient serialises a Set as `{}`:
      // send the array (it is a JSON array on the wire, and the same on the way back).
      scopes: this.scopeOptions
        .map((s) => s.scope)
        .filter((s) => this.selectedScopes.has(s)) as unknown as Set<AccessTokenScope>,
    };
    const date = this.form.value.expirationDate;
    if (date) {
      // The date picked, at the current time of day (UTC), like the deploy token form.
      const now = moment.utc();
      payload.expirationDate = moment
        .utc(date)
        .set({ hour: now.hour(), minute: now.minute(), second: now.second(), millisecond: 0 })
        .toISOString();
    }

    this.loading = true;
    this.form.disable();
    this.accessTokensApi
      .createAccessToken(payload)
      .pipe(
        finalize(() => {
          this.form.enable();
          this.loading = false;
        }),
      )
      .subscribe({
        next: (token) => {
          this.created.emit(token);
          this.toastService.show('Access token created successfully.', 'success');
        },
        error: (error: HttpErrorResponse) => {
          const code = problemCode(error);
          this.refusedName = code === ERROR_CODES.ACCESS_TOKEN_NAME_IN_USE ? payload.name : null;
          if (code === ERROR_CODES.ACCESS_TOKEN_EXPIRATION_TOO_LATE && !this.isSsoCapped && !this.expirationInvalid) {
            this.capToSsoLimit();
          }
        },
      });
  }

  /** Lowers the latest date to the 90 days of a user single sign-on manages, and moves a later pick to it. */
  private capToSsoLimit(): void {
    this.isSsoCapped = true;
    this.maxDate = moment.utc().add(SSO_MANAGED_TOKEN_MAX_DAYS, 'days').format('YYYY-MM-DD');
    if (this.form.value.expirationDate > this.maxDate) {
      this.form.patchValue({ expirationDate: this.maxDate });
    }
  }
}
