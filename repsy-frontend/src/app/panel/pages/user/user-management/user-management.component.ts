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
import { Component, ElementRef, OnDestroy, OnInit } from '@angular/core';
import { FormsModule, ReactiveFormsModule } from '@angular/forms';
import { ActivatedRoute, Router } from '@angular/router';
import moment from 'moment';
import { catchError, EMPTY, filter, finalize, map, Observable, Subject, Subscription, switchMap, timer } from 'rxjs';

import { PagedModelUserResponse, UserResponse } from '../../../../../generated/api';
import { AuthService } from '../../../../auth/pages/services/auth.service';
import { DropdownComponent } from '../../../shared/components/dropdown/dropdown.component';
import { EmptyListComponent } from '../../../shared/components/empty-list/empty-list.component';
import { DangerModalService } from '../../../shared/components/modals/danger-modal/danger-modal.service';
import { UserCreateModalComponent } from '../../../shared/components/modals/user-create-modal/user-create-modal.component';
import { UserEditModalComponent } from '../../../shared/components/modals/user-edit-modal/user-edit-modal.component';
import { UserResetPasswordModalComponent } from '../../../shared/components/modals/user-reset-password-modal/user-reset-password-modal.component';
import { PaginationComponent } from '../../../shared/components/pagination/pagination.component';
import { SearchboxComponent } from '../../../shared/components/searchbox/searchbox.component';
import { ToastService } from '../../../shared/components/toast/toast.service';
import { TooltipComponent } from '../../../shared/components/tooltip/tooltip.component';
import { restoreListFocus } from '../../../shared/utils/list-focus-restore.utils';
import {
  readListPageParam,
  readListQueryParam,
  updateListQueryParams,
} from '../../../shared/utils/list-query-params.utils';
import { UserService } from '../services/user.service';

/** How long the search box must be idle before the typed text is sent to the server. */
export const USER_SEARCH_DEBOUNCE_MS = 250;

/** One request of the list: what the server is asked for. */
interface ListRequest {
  q: string;
  page: number;
  /** Whatever had the keyboard focus when this request was dispatched (RPS-1669), or `null`/`body` for
   *  a mouse-driven one; the fallback below only reclaims the focus once its own control is really gone. */
  previouslyFocused?: Element | null;
}

@Component({
  selector: 'app-user-management',
  imports: [
    FormsModule,
    ReactiveFormsModule,
    UserCreateModalComponent,
    UserEditModalComponent,
    UserResetPasswordModalComponent,
    PaginationComponent,
    NgOptimizedImage,
    TooltipComponent,
    CommonModule,
    DropdownComponent,
    EmptyListComponent,
    SearchboxComponent,
  ],
  templateUrl: './user-management.component.html',
  styleUrl: './user-management.component.css',
})
export class UserManagementComponent implements OnInit, OnDestroy {
  operationLock = false;
  pageNum = 0;
  pageSize = 10;
  users: UserResponse[];
  pagedData: PagedModelUserResponse = { content: [], page: { size: 0, number: 0, totalElements: 0, totalPages: 0 } };
  showCreateUserModal = false;
  showEditUserModal = false;
  showResetPasswordModal = false;
  selectedUser: UserResponse;
  /** The text of the search box: it is emptied whenever the list is loaded without the search, so box and list agree. */
  searchQuery = '';
  /** The search the list currently shows; `searchQuery` runs ahead of it while the typing is debounced. */
  appliedQuery = '';
  newPassword: string;
  /** Admins on the server (not only on the loaded page); null until the first answer arrives. */
  adminCount: number | null = null;
  /**
   * Whether the SSO connection is on and requires SSO (RPS-2933): a user it manages then has no password to reset.
   * False until known, and when it cannot be read: the server still refuses the reset (403 `ssoRequired`).
   */
  isSsoRequired = false;

  private readonly requests$ = new Subject<ListRequest>();
  private readonly typedSearches$ = new Subject<string>();
  private readonly subscriptions = new Subscription();
  private adminCountSubscription?: Subscription;

  constructor(
    private readonly route: ActivatedRoute,
    private readonly router: Router,
    private readonly userService: UserService,
    private readonly toastService: ToastService,
    private readonly dangerModalService: DangerModalService,
    private readonly authService: AuthService,
    private readonly elementRef: ElementRef<HTMLElement>,
  ) {
    // A request supersedes the one before it: switchMap unsubscribes from it, which cancels it on the wire,
    // so a slow answer of an old search never reaches the view.
    this.subscriptions.add(
      this.requests$
        .pipe(
          switchMap((request) =>
            this.userService.listUsers(request.q || undefined, request.page, this.pageSize).pipe(
              map((pagedModel) => ({ request, pagedModel })),
              // The HTTP error interceptor already shows the toast; the rows on screen stay.
              catchError(() => EMPTY),
            ),
          ),
        )
        .subscribe(({ request, pagedModel }) => {
          this.pagedData = pagedModel;
          this.users = pagedModel.content ?? [];
          // RPS-1669: a row's own menu button is gone once the row that had it is deleted, and nothing
          // else claims the focus; this reclaims it once the new rows are in, only when that happened.
          restoreListFocus(request.previouslyFocused, this.elementRef.nativeElement);
        }),
    );

    // The typed text is sent once the box has been idle; a reload that emptied the box meanwhile drops it.
    this.subscriptions.add(
      this.typedSearches$
        .pipe(
          switchMap((text) => timer(USER_SEARCH_DEBOUNCE_MS).pipe(map(() => text))),
          filter((text) => text === this.searchQuery),
        )
        .subscribe((text) => this.applySearch(text)),
    );

    // RPS-1668: the search and the page live in the URL, so a reload or a Back navigation restores
    // exactly what was left instead of an unfiltered, first page.
    const initialQuery = readListQueryParam(this.route, 'q') ?? '';
    const initialPage = readListPageParam(this.route, 'page', 0);
    this.searchQuery = initialQuery;
    this.appliedQuery = initialQuery;
    this.pageNum = initialPage;
  }

  ngOnInit(): void {
    this.fetchUsers();
    this.subscriptions.add(
      this.userService.isSsoRequired().subscribe({
        next: (required) => (this.isSsoRequired = required),
        error: () => {},
      }),
    );
  }

  /** Whether the row offers a password reset: not for a user held to single sign-on. */
  canResetPassword(user: UserResponse): boolean {
    return !(this.isSsoRequired && user.ssoManaged);
  }

  suspendUser(user: UserResponse): void {
    this.dangerModalService.showWithMessage(
      'Suspend User',
      'Suspend',
      `"${user.username}" is signed out everywhere, and every personal access token, CLI login and connected ` +
        'application of the account is revoked. It cannot sign in until you reactivate it; the revoked tokens stay ' +
        'revoked.',
      () => this.runLifecycleAction(this.userService.suspendUser(user.id), `${user.username} suspended`),
    );
  }

  reactivateUser(user: UserResponse): void {
    this.runLifecycleAction(this.userService.reactivateUser(user.id), `${user.username} can sign in again`);
  }

  releaseUser(user: UserResponse): void {
    this.dangerModalService.showWithMessage(
      'Release from single sign-on',
      'Release',
      `"${user.username}" becomes a local user: it is no longer held to single sign-on and its tokens are no longer ` +
        'capped at 90 days. It can still sign in through SSO. A user ' +
        'single sign-on created has no password: reset its password to give it one.',
      () => this.runLifecycleAction(this.userService.releaseUser(user.id), `${user.username} released from SSO`),
    );
  }

  private runLifecycleAction(call: Observable<UserResponse>, successMsg: string): void {
    this.operationLock = true;
    call
      .pipe(
        finalize(() => {
          this.operationLock = false;
        }),
      )
      .subscribe({
        next: () => {
          this.fetchUsers();
          this.toastService.show(successMsg, 'success');
        },
        // The HTTP error interceptor already shows the failure (409 `ssoMemberNotManaged`).
        error: () => {},
      });
  }

  ngOnDestroy(): void {
    this.subscriptions.unsubscribe();
    this.adminCountSubscription?.unsubscribe();
  }

  /** Loads the current page of the current search, and the admin count that goes with it.
   *  `previouslyFocused` lets a caller (a delete, whose opener is about to vanish) name the control that
   *  had the focus before it starts asking (RPS-1669), instead of the moment this reload actually goes
   *  out; a plain reload needs no fallback and leaves it out. */
  fetchUsers(previouslyFocused: Element | null = null): void {
    this.syncUrl();
    this.requests$.next({ q: this.appliedQuery, page: this.pageNum, previouslyFocused });
    this.adminCountSubscription?.unsubscribe();
    this.adminCountSubscription = this.userService.countAdmins().subscribe({
      next: (count) => {
        this.adminCount = count;
      },
      // The HTTP error interceptor already shows the failure; the last known count stays.
      error: () => {},
    });
  }

  loadPage(pageNum: number): void {
    this.pageNum = pageNum;
    this.fetchUsers();
  }

  /** Called on every keystroke; the request goes out when the typing pauses, and it starts from the first page. */
  search(username: string): void {
    this.searchQuery = username;
    this.typedSearches$.next(username);
  }

  refreshPage(): void {
    this.pageNum = 0;
    this.searchQuery = '';
    this.appliedQuery = '';
    this.fetchUsers();
  }

  /**
   * After an edit or a delete the list reloads without the old search: the user that was just renamed
   * or removed may no longer match it, which would empty the list. The page index goes back to the
   * first page only when there was a search, since it was counted within the searched list.
   */
  resetSearch(): void {
    if (this.searchQuery || this.appliedQuery) {
      this.searchQuery = '';
      this.appliedQuery = '';
      this.pageNum = 0;
    }
  }

  userUpdated(): void {
    this.resetSearch();
    this.fetchUsers();
  }

  createUser(): void {
    this.showCreateUserModal = true;
  }

  editUser(user: UserResponse): void {
    this.selectedUser = user;
    this.showEditUserModal = true;
  }

  resetPassword(user: UserResponse): void {
    this.dangerModalService.showWithMessage('Reset Password', 'Reset', this.resetPasswordMessage(user), () => {
      this.operationLock = true;

      this.userService
        .resetPassword(user.id)
        .pipe(
          finalize(() => {
            this.operationLock = false;
          }),
        )
        .subscribe({
          next: (password) => {
            this.newPassword = password;
            this.selectedUser = user;
            this.showResetPasswordModal = true;
            this.toastService.show('Password reset successfully', 'success');
          },
          // The HTTP error interceptor already shows the failure (a user deleted under the open page is a 404).
          // Without a handler the error also reached the global handler as an unhandled error (RPS-1650).
          error: () => {},
        });
    });
  }

  resetPasswordMessage(user: UserResponse): string {
    const message =
      `A new random password for "${user.username}" is generated and shown to you once. ` +
      'The current password stops working and every signed-in session and CLI login of that account is revoked.';
    if (user.username !== this.authService.username) {
      return message;
    }
    return (
      `${message} This is your own account: you will be signed out and must sign in again with the new password. ` +
      'To keep your session, change it under Profile instead.'
    );
  }

  deleteUser(user: UserResponse): void {
    // Check if trying to delete the last admin
    if (user.role === 'ADMIN' && this.isLastAdmin()) {
      this.toastService.show('Cannot delete the last admin user. Create another admin first.', 'error');
      return;
    }

    const successMsg = 'User deleted successfully';
    // Captured now (RPS-1669): by the time the reload actually fires, the danger modal has already
    // closed and, since its own opener (this row's menu item) is gone, given up on restoring the focus.
    const previouslyFocused = document.activeElement;
    this.dangerModalService.show('Delete User', 'Delete', () => {
      this.operationLock = true;

      this.userService
        .deleteUser(user.id)
        .pipe(
          finalize(() => {
            this.operationLock = false;
          }),
        )
        .subscribe({
          next: () => {
            // Deleting the only row of a later page leaves that page empty: go back to the first one.
            if (this.users.length === 1 && this.pageNum > 0) {
              this.pageNum = 0;
            }
            this.resetSearch();
            this.fetchUsers(previouslyFocused);
            this.toastService.show(successMsg, 'success');
          },
          // The HTTP error interceptor already shows the failure; see resetPassword (RPS-1650).
          error: () => {},
        });
    });
  }

  /**
   * Whether the admin about to be deleted or demoted is the last one on the server (RPS-1246). The
   * count comes from the server, so a search or a page holding a single admin does not matter. The
   * server still refuses the change for the real last admin, so an unknown count (null) lets it through.
   */
  protected isLastAdmin(): boolean {
    return this.adminCount !== null && this.adminCount <= 1;
  }

  timeAgo(date: Date | string | null): string {
    if (!date) {
      return '';
    }
    return moment(date).fromNow();
  }

  getRoleBadgeClass(role: string): string {
    switch (role) {
      case 'ADMIN':
        return 'badge-admin';
      case 'USER':
        return 'badge-user';
      default:
        return 'badge-default';
    }
  }

  private applySearch(text: string): void {
    this.appliedQuery = text;
    this.pageNum = 0;
    this.fetchUsers();
  }

  /** Keeps the URL's `q` and `page` query params in step with what `fetchUsers` is about to load (RPS-1668). */
  private syncUrl(): void {
    updateListQueryParams(this.router, this.route, {
      q: this.appliedQuery || null,
      page: this.pageNum || null,
    });
  }

  protected readonly moment = moment;
}
