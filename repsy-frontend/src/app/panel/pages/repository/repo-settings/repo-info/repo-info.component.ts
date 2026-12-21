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

import { Component, Input, OnInit } from '@angular/core';
import { FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { Router, RouterLink } from '@angular/router';
import { finalize } from 'rxjs/operators';

import { RepoPermissionInfo, ReposApi, RepoUpdateForm } from '../../../../../../generated/api';
import { idFactory } from '../../../../../shared/utils/unique-id';
import {
  DESCRIPTION_MAX_LENGTH,
  DESCRIPTION_MAX_MESSAGE,
  descriptionValidators,
} from '../../../../../shared/validators/description.validators';
import { DangerModalService } from '../../../../shared/components/modals/danger-modal/danger-modal.service';
import { ToastService } from '../../../../shared/components/toast/toast.service';
import { reservedRepoNameValidator } from '../../../../shared/utils/reserved-repo-names';

@Component({
  selector: 'app-repo-info',
  templateUrl: './repo-info.component.html',
  standalone: true,
  imports: [ReactiveFormsModule, RouterLink],
})
export class RepoInfoComponent implements OnInit {
  /** Element ids of this instance: see `idFactory`. */
  readonly id = idFactory('repo-info');

  @Input() repoType: string;
  @Input() activeRepository: RepoPermissionInfo;
  renameForm: FormGroup;
  descriptionForm: FormGroup;

  loading = false;
  private = false;
  readonly descriptionMaxLength = DESCRIPTION_MAX_LENGTH;
  readonly descriptionMaxMessage = DESCRIPTION_MAX_MESSAGE;

  constructor(
    private readonly reposApi: ReposApi,
    private readonly toastService: ToastService,
    private readonly dangerModalService: DangerModalService,
    private readonly router: Router,
  ) {
    this.renameForm = new FormGroup({
      name: new FormControl('', [
        Validators.required,
        Validators.maxLength(25),
        Validators.pattern(/^\w[\w-]*$/),
        reservedRepoNameValidator(),
      ]),
    });

    this.descriptionForm = new FormGroup({
      description: new FormControl('', descriptionValidators()),
    });
  }

  ngOnInit(): void {
    this.renameForm?.get('name').setValue(this.activeRepository.repoName);
    this.descriptionForm?.get('description').setValue(this.activeRepository.description);
  }

  renameRepo() {
    const form: RepoUpdateForm = { name: this.renameForm.value.name };

    this.dangerModalService.show('Rename Repository', 'Rename', () => {
      this.loading = true;
      this.renameForm.disable();

      this.reposApi
        .updateRepo(this.activeRepository.repoName, form)
        .pipe(
          finalize(() => {
            this.loading = false;
            this.renameForm.enable();
          }),
        )
        .subscribe({
          next: () => {
            this.router.navigate([this.renameForm.get('name').value, 'settings']);
            this.toastService.show('Repository renamed successfully', 'success');
          },
          error: () => {},
        });
    });
  }

  updateRepoDescription() {
    const form: RepoUpdateForm = { description: this.descriptionForm.value.description };

    this.loading = true;
    this.renameForm.disable();

    this.reposApi
      .updateRepo(this.activeRepository.repoName, form)
      .pipe(
        finalize(() => {
          this.loading = false;
          this.renameForm.enable();
        }),
      )
      .subscribe({
        next: () => {
          this.toastService.show('Repository description updated successfully', 'success');
          this.activeRepository.description = form.description;
          this.resetDescriptionForm();
        },
        error: () => {},
      });
  }

  /**
   * RPS-2943: on focus Chrome only scrolls a text field until its caret shows, so a tall textarea whose top
   * edge is on screen stays half below the fold. Bring the whole field into view (Cloud: RPS-2941).
   */
  revealWhole(event: FocusEvent) {
    (event.target as HTMLElement).scrollIntoView({ block: 'nearest' });
  }

  resetForms() {
    this.resetRenameForm();
    this.resetDescriptionForm();
  }

  private resetRenameForm() {
    this.renameForm?.reset();
    this.renameForm?.get('name').setValue(this.activeRepository.repoName);
  }

  private resetDescriptionForm() {
    this.descriptionForm?.reset();
    this.descriptionForm?.get('description').setValue(this.activeRepository.description);
  }
}
