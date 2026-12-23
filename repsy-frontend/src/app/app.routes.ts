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

import { Routes } from '@angular/router';

import { AuthRedirectComponent } from './auth/components/redirect/auth-redirect.component';
import { adminGuard } from './auth/guards/admin.guard';
import { AuthGuard } from './auth/guards/auth.guard';
import { AuthRedirectGuard } from './auth/guards/auth-redirect.guard';
import { LoginComponent } from './auth/pages/login/login.component';
import { SsoCallbackComponent } from './auth/pages/sso/sso-callback/sso-callback.component';
import { SsoLinkComponent } from './auth/pages/sso/sso-link/sso-link.component';
import { AuditLogPageComponent } from './panel/pages/audit-log/audit-log-page.component';
import { CliAuthComponent } from './panel/pages/cli-auth/cli-auth.component';
import { ConnectorAuthComponent } from './panel/pages/connector-auth/connector-auth.component';
import { NotFoundComponent } from './panel/pages/not-found/not-found.component';
import { ProfileComponent } from './panel/pages/profile/profile.component';
import { repoTypeResolver } from './panel/pages/repository/repo-entry/repo-type.resolver';
import { RepositoryWrapperComponent } from './panel/pages/repository/repo-entry/repository-wrapper.component';
import { RepositoryComponent } from './panel/pages/repository/repository.component';
import { SecurityComponent } from './panel/pages/security/security.component';
import { SecurityComponentsComponent } from './panel/pages/security-components/security-components.component';
import { SettingsComponent } from './panel/pages/settings/settings.component';
import { SsoSettingsComponent } from './panel/pages/sso-settings/sso-settings.component';
import { StorageEncryptionComponent } from './panel/pages/storage-encryption/storage-encryption.component';
import { TeamComponent } from './panel/pages/team/team/team.component';
import { TeamsComponent } from './panel/pages/team/teams/teams.component';
import { UserManagementComponent } from './panel/pages/user/user-management/user-management.component';
import { PanelLayoutComponent } from './panel/shared/layout/panel-layout.component';

// RPS-1158: the fixed top-level routes below (plus 'api', 'assets' and 'favicon.ico', served by
// the API port ahead of the SPA, and 'counts' and 'security-summary', the literal segments next to
// {repoName} under /api/repos/) are reserved and cannot be used as a repository name. Keep
// panel/shared/utils/reserved-repo-names.ts and the backend's
// io.repsy.os.shared.repo.utils.RepoUtils.RESERVED_REPO_NAMES in sync with this list.
export const routes: Routes = [
  {
    path: 'login',
    pathMatch: 'full',
    canActivate: [AuthRedirectGuard],
    title: 'repsy | Login',
    component: LoginComponent,
  },
  // RPS-2935: where the API sends the browser back after an SSO sign-in, in the layout of the login page and open to
  // everyone (the page itself turns the hand-off code into a session). Two segments, ahead of the panel's ':repoName'
  // like 'cli/auth'.
  {
    path: 'sso/callback',
    pathMatch: 'full',
    title: 'repsy | Single Sign-On',
    component: SsoCallbackComponent,
  },
  {
    path: '',
    pathMatch: 'full',
    component: AuthRedirectComponent,
  },
  {
    path: '',
    component: PanelLayoutComponent,
    children: [
      {
        path: 'profile',
        pathMatch: 'full',
        canActivate: [AuthGuard],
        title: 'repsy | Account',
        component: ProfileComponent,
      },
      // RPS-2002: nested under the reserved `profile` so no new reserved repository name is needed.
      {
        path: 'profile/settings',
        pathMatch: 'full',
        canActivate: [AuthGuard],
        title: 'repsy | Settings',
        component: SettingsComponent,
      },
      {
        path: 'repositories',
        pathMatch: 'full',
        canActivate: [AuthGuard],
        title: 'repsy | Repositories',
        component: RepositoryComponent,
      },
      {
        path: 'users',
        pathMatch: 'full',
        canActivate: [AuthGuard, adminGuard],
        title: 'repsy | User Management',
        component: UserManagementComponent,
      },
      // RPS-2877: the teams of the instance, nested under the reserved `users` so no new reserved repository name
      // is needed. Every user reads them; an ADMIN changes them.
      {
        path: 'users/teams',
        pathMatch: 'full',
        canActivate: [AuthGuard],
        title: 'repsy | Teams',
        component: TeamsComponent,
      },
      // RPS-2935: the single sign-on of the instance, for its ADMINs, nested under the reserved `users` like the
      // teams so no new reserved repository name is needed.
      {
        path: 'users/sso',
        pathMatch: 'full',
        canActivate: [AuthGuard, adminGuard],
        title: 'repsy | Single Sign-On',
        component: SsoSettingsComponent,
      },
      {
        path: 'users/teams/:teamSlug',
        pathMatch: 'full',
        canActivate: [AuthGuard],
        title: 'repsy | Team',
        component: TeamComponent,
      },
      {
        path: 'security',
        pathMatch: 'full',
        canActivate: [AuthGuard, adminGuard],
        title: 'repsy | Security',
        component: SecurityComponent,
      },
      // RPS-2818: the component search across the SBOMs of every repository.
      // RPS-2951: the key page of the storage encryption, nested under the reserved `security` so no new reserved
      // repository name is needed.
      {
        path: 'security/storage-encryption',
        pathMatch: 'full',
        canActivate: [AuthGuard, adminGuard],
        title: 'repsy | Storage encryption',
        component: StorageEncryptionComponent,
      },
      {
        path: 'security/components',
        pathMatch: 'full',
        canActivate: [AuthGuard, adminGuard],
        title: 'repsy | Components',
        component: SecurityComponentsComponent,
      },
      // RPS-2849: the audit log of the instance.
      {
        path: 'audit-log',
        pathMatch: 'full',
        canActivate: [AuthGuard, adminGuard],
        title: 'repsy | Audit Log',
        component: AuditLogPageComponent,
      },
      // RPS-1905: two segments, ahead of ':repoName' (which would otherwise read it as the page `auth`
      // of a repository named `cli`).
      {
        path: 'cli/auth',
        pathMatch: 'full',
        canActivate: [AuthGuard],
        title: 'repsy | CLI Sign In',
        component: CliAuthComponent,
      },
      // RPS-2935: links an SSO identity to the signed-in user after an `ssoLinkRequired` callback, ahead of
      // ':repoName' like 'cli/auth'.
      {
        path: 'sso/link',
        pathMatch: 'full',
        canActivate: [AuthGuard],
        title: 'repsy | Link Single Sign-On',
        component: SsoLinkComponent,
      },
      // RPS-2660: the consent page of a connected application, ahead of ':repoName' like 'cli/auth'.
      {
        path: 'connector/auth',
        pathMatch: 'full',
        canActivate: [AuthGuard],
        title: 'repsy | Connect an Application',
        component: ConnectorAuthComponent,
      },
      {
        path: 'not-found',
        component: NotFoundComponent,
        title: 'repsy | Not Found',
      },

      {
        path: ':repoName',
        component: RepositoryWrapperComponent,
        canActivate: [AuthGuard],
        resolve: {
          repoData: repoTypeResolver,
        },
        children: [
          {
            path: '',
            loadChildren: () =>
              import('./panel/pages/repository/repo-entry/repository-dynamic.routes').then(
                (m) => m.REPOSITORY_DYNAMIC_ROUTES,
              ),
          },
        ],
      },
    ],
  },

  // Anything no route above matches ends up on the 404 page inside the panel layout, like `/not-found`.
  {
    path: '**',
    redirectTo: 'not-found',
  },
];
