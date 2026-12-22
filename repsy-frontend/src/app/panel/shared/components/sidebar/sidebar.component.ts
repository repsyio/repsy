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
import { Component, EventEmitter, Input, OnInit, Output, signal } from '@angular/core';
import { takeUntilDestroyed } from '@angular/core/rxjs-interop';
import { NavigationEnd, Router, RouterLink, RouterModule } from '@angular/router';
import { filter } from 'rxjs';

import { AuthService } from '../../../../auth/pages/services/auth.service';
import { ProfileService } from '../../../pages/profile/services/profile.service';
import { DialogDirective } from '../../directives/dialog.directive';

@Component({
  selector: 'app-sidebar',
  imports: [RouterModule, CommonModule, RouterLink, NgOptimizedImage, DialogDirective],
  templateUrl: './sidebar.component.html',
  styleUrl: './sidebar.component.css',
})
export class SidebarComponent implements OnInit {
  @Input() isMobileMenuOpen = false;
  @Output() closeModal = new EventEmitter<Event>();

  username: string;
  /**
   * A signal, not a field (RPS-1456): at "/" the dashboard is created inside the OnPush
   * `AuthRedirectComponent`, so this view is only checked again when something marks it. A plain field
   * set by the profile answer left Users and Security hidden whenever that answer was the last event
   * of the page (a slow host); a signal read by the template refreshes the view by itself.
   */
  readonly isAdmin = signal(false);

  constructor(
    private readonly authService: AuthService,
    private readonly profileFacadeService: ProfileService,
    private readonly router: Router,
  ) {
    // Any navigation (a link, the browser's back button) leaves the mobile menu closed.
    this.router.events
      .pipe(
        filter((event) => event instanceof NavigationEnd),
        takeUntilDestroyed(),
      )
      .subscribe(() => this.closeIfOpen());
  }

  ngOnInit(): void {
    this.username = localStorage.getItem('username');
    this.loadUserRole();
  }

  private loadUserRole(): void {
    this.profileFacadeService.get().subscribe({
      next: (profile) => {
        this.isAdmin.set(profile.role === 'ADMIN');
      },
      error: (error) => {
        console.error('Failed to load user role:', error);
        this.isAdmin.set(false);
      },
    });
  }

  logOut(): void {
    this.authService.logOut();
    this.router.navigateByUrl('login');
  }

  // Escape itself is handled by the `appDialog` directive on the mobile drawer's content (RPS-1669):
  // it only exists, and only reacts, while the drawer is actually open and is the topmost open dialog.
  private closeIfOpen(): void {
    if (this.isMobileMenuOpen) {
      this.closeMobileMenu();
    }
  }

  closeMobileMenu(): void {
    this.closeModal.emit();
  }

  /**
   * Whether Repositories is the current page. The list keeps its search, type and page in the query string
   * (RPS-1668), so the path is compared without it (RPS-2961, as Repsy Cloud does since RPS-2885).
   */
  isActive(): boolean {
    const url = this.router.url.split(/[?#]/)[0];
    const segments = url.split('/');
    const valid = ['maven', 'npm', 'docker', 'pypi', 'cargo', 'golang', 'helm', 'nuget', 'ruby'];

    return valid.includes(segments[1]) || url === '/repositories';
  }
}
