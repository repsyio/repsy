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
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { of, throwError } from 'rxjs';

import { DatabaseBackupInfo, DatabaseBackupsApi } from '../../../../../generated/api';
import { ToastService } from '../../../shared/components/toast/toast.service';
import { DatabaseBackupComponent, databaseBackupErrorOf } from './database-backup.component';

const ON: DatabaseBackupInfo = {
  enabled: true,
  running: false,
  dialect: 'postgresql',
  schedule: '0 30 2 * * *',
  keep: 7,
  store: 's3://backups/repsy/',
  lastSuccessAt: '2026-12-23T02:30:05Z',
  backups: [
    {
      name: 'repsy-db-20261223T023000000Z-mk-0123456789abcdef.postgresql.rbk',
      createdAt: '2026-12-23T02:30:00Z',
      keyId: 'mk-0123456789abcdef',
      currentKey: true,
      size: 20480,
    },
    {
      name: 'repsy-db-20261222T023000000Z-mk-fedcba9876543210.postgresql.rbk',
      createdAt: '2026-12-22T02:30:00Z',
      keyId: 'mk-fedcba9876543210',
      currentKey: false,
      size: 10240,
    },
  ],
};

const OFF: DatabaseBackupInfo = {
  enabled: false,
  running: false,
  dialect: 'h2',
  schedule: '0 30 2 * * *',
  keep: 7,
  backups: [],
};

const problem = (status: number, code: string): HttpErrorResponse =>
  new HttpErrorResponse({ status, error: { status, code, detail: `detail of ${code}` } });

describe('DatabaseBackupComponent', () => {
  let api: jasmine.SpyObj<DatabaseBackupsApi>;
  let toast: jasmine.SpyObj<ToastService>;
  let fixture: ComponentFixture<DatabaseBackupComponent>;

  async function create(): Promise<void> {
    fixture = TestBed.createComponent(DatabaseBackupComponent);
    await settle();
  }

  async function settle(): Promise<void> {
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  function query<T extends HTMLElement = HTMLElement>(testId: string): T | null {
    return fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);
  }

  beforeEach(() => {
    api = jasmine.createSpyObj<DatabaseBackupsApi>('DatabaseBackupsApi', ['getDatabaseBackups', 'runDatabaseBackup']);
    api.getDatabaseBackups.and.returnValue(of(ON) as never);
    api.runDatabaseBackup.and.returnValue(of(undefined) as never);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    TestBed.configureTestingModule({
      imports: [DatabaseBackupComponent],
      providers: [
        { provide: DatabaseBackupsApi, useValue: api },
        { provide: ToastService, useValue: toast },
      ],
    });
  });

  it('lists the stored backups and says which need an older recovery file', async () => {
    await create();

    expect(query('database-backup-state')!.textContent!.trim()).toBe('On');
    expect(query('database-backup-store')!.textContent).toContain('s3://backups/repsy/');
    const rows = fixture.nativeElement.querySelectorAll('[data-testid="database-backup-item"]');
    expect(rows).toHaveSize(2);
    expect(rows[0].textContent).not.toContain('needs the recovery file');
    expect(rows[1].textContent).toContain('needs the recovery file of this key');
  });

  it('links to the restore procedure in the docs', async () => {
    await create();

    expect(query('database-backup-docs')!.getAttribute('href')).toBe(
      'https://docs.repsy.io/os/administration/encrypted-cloud-storage/backing-up-and-restoring-the-database/#restoring-on-a-new-machine',
    );
  });

  it('says when the backup is off and does not offer a run', async () => {
    api.getDatabaseBackups.and.returnValue(of(OFF) as never);
    await create();

    expect(query('database-backup-off')).not.toBeNull();
    expect(query<HTMLButtonElement>('database-backup-run')!.disabled).toBeTrue();
  });

  it('shows why the last backup failed', async () => {
    api.getDatabaseBackups.and.returnValue(
      of({ ...ON, lastFailureAt: '2026-12-23T02:30:01Z', lastError: 'pg_dump failed' }) as never,
    );
    await create();

    expect(query('database-backup-last-error')!.textContent).toContain('pg_dump failed');
  });

  it('starts a backup and reloads the list', async () => {
    await create();

    query<HTMLButtonElement>('database-backup-run')!.click();
    await settle();

    expect(api.runDatabaseBackup).toHaveBeenCalled();
    expect(api.getDatabaseBackups).toHaveBeenCalledTimes(2);
    expect(toast.show).toHaveBeenCalledWith('Backup started: it is listed here once it is stored', 'success');
  });

  it('does not start a second backup while one runs', async () => {
    api.getDatabaseBackups.and.returnValue(of({ ...ON, running: true }) as never);
    await create();

    fixture.componentInstance.run();

    expect(api.runDatabaseBackup).not.toHaveBeenCalled();
  });

  it('explains a refused run', async () => {
    api.runDatabaseBackup.and.returnValue(throwError(() => problem(409, 'databaseBackupRunning')) as never);
    await create();

    query<HTMLButtonElement>('database-backup-run')!.click();
    await settle();

    expect(query('database-backup-error')!.textContent).toContain('A database backup is already running.');
  });

  it('offers a retry when the backups cannot be loaded', async () => {
    api.getDatabaseBackups.and.returnValue(throwError(() => problem(500, 'errorOccurred')) as never);
    await create();

    expect(query('database-backup-load-failed')).not.toBeNull();
    api.getDatabaseBackups.and.returnValue(of(ON) as never);
    query<HTMLButtonElement>('database-backup-retry')!.click();
    await settle();

    expect(query('database-backup-item')).not.toBeNull();
  });

  it('maps the error codes of the backup', () => {
    expect(databaseBackupErrorOf('databaseBackupDisabled')).toContain('REPSY_BACKUP_ENABLED');
    expect(databaseBackupErrorOf('databaseBackupRunning')).toBe('A database backup is already running.');
    expect(databaseBackupErrorOf('other')).toBeNull();
  });
});
