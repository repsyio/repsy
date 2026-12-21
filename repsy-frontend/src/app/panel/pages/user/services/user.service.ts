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

import { HttpContext, HttpErrorResponse } from '@angular/common/http';
import { Injectable } from '@angular/core';
import { catchError, map, Observable, of, throwError } from 'rxjs';

import {
  PagedModelUserResponse,
  SsoApi,
  UserCreateForm,
  UserResponse,
  UsersApi,
  UserUpdateForm,
} from '../../../../../generated/api';
import { ERROR_CODES } from '../../../../shared/constants/error-codes';
import { problemCode } from '../../../../shared/error-handler/problem.utils';
import { SILENT_ERROR } from '../../../../shared/interceptors/error-handler.interceptor';

@Injectable({
  providedIn: 'root',
})
export class UserService {
  constructor(
    private readonly usersApi: UsersApi,
    private readonly ssoApi: SsoApi,
  ) {}

  listUsers(q?: string, page?: number, size?: number): Observable<PagedModelUserResponse> {
    return this.usersApi.listUsers(q, page, size);
  }

  /** The number of admins on the server, whatever page or search the list shows. */
  countAdmins(): Observable<number> {
    return this.usersApi.countAdmins();
  }

  createUser(form: UserCreateForm): Observable<UserResponse> {
    return this.usersApi.createUser(form);
  }

  updateUser(userId: string, form: UserUpdateForm): Observable<UserResponse> {
    return this.usersApi.updateUser(userId, form);
  }

  deleteUser(userId: string): Observable<void> {
    return this.usersApi.deleteUser(userId).pipe(map(() => undefined));
  }

  resetPassword(userId: string): Observable<string> {
    return this.usersApi.resetPassword(userId);
  }

  /** Ends the sessions and tokens of a user SSO manages and refuses its sign-in until it is reactivated. */
  suspendUser(userId: string): Observable<UserResponse> {
    return this.usersApi.suspendUser(userId);
  }

  reactivateUser(userId: string): Observable<UserResponse> {
    return this.usersApi.reactivateUser(userId);
  }

  /** Turns a user SSO manages back into a local one. */
  releaseUser(userId: string): Observable<UserResponse> {
    return this.usersApi.releaseUser(userId);
  }

  /**
   * Whether the SSO connection holds the users it manages to single sign-on: it is on and requires SSO. No connection
   * is false; any other failure is an error, which the caller treats as unknown.
   */
  isSsoRequired(): Observable<boolean> {
    return this.ssoApi.getSsoConnection('body', false, { context: new HttpContext().set(SILENT_ERROR, true) }).pipe(
      map((info) => info.enabled && info.requireSso),
      catchError((res: HttpErrorResponse) =>
        problemCode(res) === ERROR_CODES.SSO_CONNECTION_NOT_FOUND ? of(false) : throwError(() => res),
      ),
    );
  }
}
