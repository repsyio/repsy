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
import { DatePipe, DecimalPipe } from '@angular/common';
import { HttpContext, HttpErrorResponse } from '@angular/common/http';
import { Component, OnInit } from '@angular/core';
import { firstValueFrom } from 'rxjs';

import { environment } from '../../../../../environments/environment';
import { DatabaseBackupInfo, DatabaseBackupsApi } from '../../../../../generated/api';
import { ERROR_CODES } from '../../../../shared/constants/error-codes';
import { problemCode, problemDetail } from '../../../../shared/error-handler/problem.utils';
import { SILENT_ERROR } from '../../../../shared/interceptors/error-handler.interceptor';
import { ToastService } from '../../../shared/components/toast/toast.service';

const silent = (): { context: HttpContext } => ({ context: new HttpContext().set(SILENT_ERROR, true) });

/** The message of a refused backup, or null for the problem's own detail. */
export function databaseBackupErrorOf(code: string | undefined): string | null {
  switch (code) {
    case ERROR_CODES.DATABASE_BACKUP_DISABLED:
      return 'The database backup is off: set REPSY_BACKUP_ENABLED=true on the server.';
    case ERROR_CODES.DATABASE_BACKUP_RUNNING:
      return 'A database backup is already running.';
    default:
      return null;
  }
}

/**
 * The encrypted database backup on the key page (RPS-2971), for the ADMINs: whether it runs, where the backups go,
 * the stored backups with the master key each opens with, and a backup on demand.
 */
@Component({
  selector: 'app-database-backup',
  imports: [DatePipe, DecimalPipe],
  templateUrl: './database-backup.component.html',
})
export class DatabaseBackupComponent implements OnInit {
  readonly docsUrl = `${environment.docsBase}/administration/encrypted-cloud-storage/backing-up-and-restoring-the-database/#restoring-on-a-new-machine`;

  info: DatabaseBackupInfo | null = null;
  hasLoadFailed = false;
  isWorking = false;
  actionError: string | null = null;

  constructor(
    private readonly databaseBackupsApi: DatabaseBackupsApi,
    private readonly toastService: ToastService,
  ) {}

  get canRun(): boolean {
    return !!this.info?.enabled && !this.info.running && !this.isWorking;
  }

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.hasLoadFailed = false;
    firstValueFrom(this.databaseBackupsApi.getDatabaseBackups('body', false, silent()))
      .then((info) => (this.info = info))
      .catch(() => {
        this.hasLoadFailed = true;
        this.toastService.show('The database backups could not be loaded', 'error');
      });
  }

  run(): void {
    if (!this.canRun) {
      return;
    }
    this.isWorking = true;
    this.actionError = null;
    firstValueFrom(this.databaseBackupsApi.runDatabaseBackup('body', false, silent()))
      .then(() => {
        this.toastService.show('Backup started: it is listed here once it is stored', 'success');
        this.load();
      })
      .catch((error_: HttpErrorResponse) => {
        this.actionError =
          databaseBackupErrorOf(problemCode(error_)) ?? problemDetail(error_) ?? 'The backup could not be started';
        this.toastService.show(this.actionError, 'error');
      })
      .finally(() => (this.isWorking = false));
  }
}
