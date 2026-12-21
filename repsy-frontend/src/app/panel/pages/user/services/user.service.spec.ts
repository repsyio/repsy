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

import { HttpErrorResponse } from '@angular/common/http';
import { TestBed } from '@angular/core/testing';
import { firstValueFrom, of, throwError } from 'rxjs';

import {
  PagedModelUserResponse,
  SsoApi,
  SsoConnectionInfo,
  SsoProtocol,
  UserCreateForm,
  UserResponse,
  UsersApi,
  UserUpdateForm,
} from '../../../../../generated/api';
import { describeNoAuthorizationHeader } from '../../../shared/testing/authorization-header-spec-helpers';
import { CallCase, describeCalls } from '../../repository/testing/protocol-service-spec-helpers';
import { UserService } from './user.service';

const USER: UserResponse = {
  id: 'user-1',
  username: 'alice',
  role: 'USER',
  createdAt: '2026-01-01T00:00:00Z',
  lastLoginAt: '2026-02-01T00:00:00Z',
};
const PAGE: PagedModelUserResponse = {
  content: [USER],
  page: { number: 1, size: 10, totalElements: 11, totalPages: 2 },
};
const CREATE_FORM: UserCreateForm = { username: 'bob', password: 'secret', role: 'ADMIN' };
const UPDATE_FORM: UserUpdateForm = { username: 'bobby', role: 'USER' };

describe('UserService', () => {
  let api: jasmine.SpyObj<UsersApi>;
  let ssoApi: jasmine.SpyObj<SsoApi>;
  let service: UserService;

  beforeEach(() => {
    api = jasmine.createSpyObj<UsersApi>('UsersApi', [
      'listUsers',
      'countAdmins',
      'createUser',
      'updateUser',
      'deleteUser',
      'resetPassword',
      'suspendUser',
      'reactivateUser',
      'releaseUser',
    ]);
    ssoApi = jasmine.createSpyObj<SsoApi>('SsoApi', ['getSsoConnection']);
    TestBed.configureTestingModule({
      providers: [
        { provide: UsersApi, useValue: api },
        { provide: SsoApi, useValue: ssoApi },
      ],
    });
    service = TestBed.inject(UserService);
  });

  const cases: CallCase<UserService>[] = [
    {
      name: 'listUsers with a search, a page and a size',
      invoke: (s) => s.listUsers('ali', 1, 10),
      api: () => api.listUsers,
      args: ['ali', 1, 10],
      response: PAGE,
      expected: PAGE,
    },
    {
      name: 'listUsers without filters',
      invoke: (s) => s.listUsers(),
      api: () => api.listUsers,
      args: [undefined, undefined, undefined],
      response: PAGE,
      expected: PAGE,
    },
    {
      name: 'countAdmins',
      invoke: (s) => s.countAdmins(),
      api: () => api.countAdmins,
      args: [],
      response: 3,
      expected: 3,
    },
    {
      name: 'createUser',
      invoke: (s) => s.createUser(CREATE_FORM),
      api: () => api.createUser,
      args: [CREATE_FORM],
      response: USER,
      expected: USER,
    },
    {
      name: 'updateUser',
      invoke: (s) => s.updateUser('user-1', UPDATE_FORM),
      api: () => api.updateUser,
      args: ['user-1', UPDATE_FORM],
      response: USER,
      expected: USER,
    },
    {
      name: 'deleteUser',
      invoke: (s) => s.deleteUser('user-1'),
      api: () => api.deleteUser,
      args: ['user-1'],
      response: undefined,
      expected: undefined,
    },
    {
      name: 'resetPassword',
      invoke: (s) => s.resetPassword('user-1'),
      api: () => api.resetPassword,
      args: ['user-1'],
      response: 'generated-password',
      expected: 'generated-password',
    },
    {
      name: 'suspendUser',
      invoke: (s) => s.suspendUser('user-1'),
      api: () => api.suspendUser,
      args: ['user-1'],
      response: USER,
      expected: USER,
    },
    {
      name: 'reactivateUser',
      invoke: (s) => s.reactivateUser('user-1'),
      api: () => api.reactivateUser,
      args: ['user-1'],
      response: USER,
      expected: USER,
    },
    {
      name: 'releaseUser',
      invoke: (s) => s.releaseUser('user-1'),
      api: () => api.releaseUser,
      args: ['user-1'],
      response: USER,
      expected: USER,
    },
  ];
  describeCalls(() => service, cases);

  describeNoAuthorizationHeader({
    api: () => api.listUsers,
    invoke: () => service.listUsers(),
  });

  describe('isSsoRequired', () => {
    const connection = (enabled: boolean, requireSso: boolean): SsoConnectionInfo =>
      ({
        protocol: SsoProtocol.Oidc,
        enabled,
        requireSso,
        clientSecretSet: true,
        allowedDomains: [],
      }) as unknown as SsoConnectionInfo;
    const problem = (status: number, code: string): HttpErrorResponse =>
      new HttpErrorResponse({ status, error: { status, code } });

    it('is true for a connection that is on and requires SSO', async () => {
      ssoApi.getSsoConnection.and.returnValue(of(connection(true, true)) as never);

      expect(await firstValueFrom(service.isSsoRequired())).toBeTrue();
    });

    it('is false while the connection is off, even with Require SSO stored', async () => {
      ssoApi.getSsoConnection.and.returnValue(of(connection(false, true)) as never);

      expect(await firstValueFrom(service.isSsoRequired())).toBeFalse();
    });

    it('is false without a connection', async () => {
      ssoApi.getSsoConnection.and.returnValue(throwError(() => problem(404, 'ssoConnectionNotFound')));

      expect(await firstValueFrom(service.isSsoRequired())).toBeFalse();
    });

    it('fails on any other error, so the caller keeps it unknown', async () => {
      ssoApi.getSsoConnection.and.returnValue(throwError(() => problem(500, 'internalError')));

      await expectAsync(firstValueFrom(service.isSsoRequired())).toBeRejected();
    });
  });
});
