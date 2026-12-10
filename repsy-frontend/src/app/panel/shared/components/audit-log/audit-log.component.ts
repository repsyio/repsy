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

import { CommonModule } from '@angular/common';
import { HttpErrorResponse } from '@angular/common/http';
import { Component, Input, OnInit } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { finalize } from 'rxjs';

import { environment } from '../../../../../environments/environment';
import { AuditEventItem, AuditOutcome } from '../../../../../generated/api';
import { SpinnerComponent } from '../../../../shared/components/spinner/spinner.component';
import {
  AUDIT_ACTION_GROUPS,
  AUDIT_ACTOR_ICONS,
  AUDIT_ACTOR_TYPE_LABELS,
  AUDIT_ALL_ACTIONS,
  AUDIT_ALL_OUTCOMES,
  AUDIT_CUSTOM_RANGE,
  AUDIT_DEFAULT_RANGE,
  AUDIT_OUTCOME_LABELS,
  AUDIT_PAGE_SIZES,
  AUDIT_RANGE_PRESETS,
} from '../../../../shared/constants/audit-actions';
import { problemOf } from '../../../../shared/error-handler/problem.utils';
import { AuditExportFormat, AuditLogFilter, AuditLogService } from '../../services/audit-log.service';
import {
  auditActionLabel,
  auditActionsOfGroup,
  auditRangeStart,
  localDateTimeToIso,
} from '../../utils/audit-log.utils';
import { saveBlob } from '../../utils/save-blob.utils';
import { PaginationComponent } from '../pagination/pagination.component';
import { SearchboxComponent } from '../searchbox/searchbox.component';
import { SelectorComponent } from '../selector/selector.component';
import { ToastService } from '../toast/toast.service';

const PAGE_SIZE_SUFFIX = ' per page';

/**
 * The audit log (RPS-2849): the events of the instance, or of one repository when `repoName` is set, with the date
 * range, action group, outcome, actor and text filters, paging, a row that expands to its details, and the CSV and
 * JSON export of the same filters.
 */
@Component({
  selector: 'app-audit-log',
  standalone: true,
  imports: [CommonModule, FormsModule, PaginationComponent, SearchboxComponent, SelectorComponent, SpinnerComponent],
  templateUrl: './audit-log.component.html',
})
export class AuditLogComponent implements OnInit {
  /** The repository whose events are listed; the whole instance when unset. */
  @Input() repoName?: string;

  readonly rangePresets = AUDIT_RANGE_PRESETS;
  /** The audit log page of the docs, which the Learn more link opens. */
  readonly docsUrl = `${environment.docsBase}/getting-started/audit-log/`;
  readonly customRange = AUDIT_CUSTOM_RANGE;
  readonly actionOptions = [AUDIT_ALL_ACTIONS, ...AUDIT_ACTION_GROUPS.map((group) => group.label)];
  readonly outcomeOptions = [AUDIT_ALL_OUTCOMES, ...Object.values(AUDIT_OUTCOME_LABELS)];
  readonly pageSizeOptions = AUDIT_PAGE_SIZES.map((size) => size + PAGE_SIZE_SUFFIX);

  isLoading = true;
  hasError = false;
  events: AuditEventItem[] = [];
  totalElements = 0;
  totalPages = 0;
  pageNum = 0;
  pageSize = AUDIT_PAGE_SIZES[0];
  exporting: AuditExportFormat | null = null;

  rangePreset = AUDIT_DEFAULT_RANGE;
  customFrom = '';
  customTo = '';
  actionOption = AUDIT_ALL_ACTIONS;
  outcomeOption = AUDIT_ALL_OUTCOMES;
  actorName = '';
  query = '';

  private readonly expanded = new Set<string>();

  constructor(
    private readonly auditLogService: AuditLogService,
    private readonly toastService: ToastService,
  ) {}

  ngOnInit(): void {
    this.loadEvents();
  }

  get pageSizeOption(): string {
    return this.pageSize + PAGE_SIZE_SUFFIX;
  }

  get showsRepoColumn(): boolean {
    return !this.repoName;
  }

  actionLabel(event: AuditEventItem): string {
    return auditActionLabel(event.action);
  }

  actorIcon(event: AuditEventItem): string {
    return AUDIT_ACTOR_ICONS[event.actorType] ?? 'ri-user-line';
  }

  actorTypeLabel(event: AuditEventItem): string {
    return AUDIT_ACTOR_TYPE_LABELS[event.actorType] ?? event.actorType;
  }

  outcomeLabel(event: AuditEventItem): string {
    return AUDIT_OUTCOME_LABELS[event.outcome] ?? event.outcome;
  }

  detailsOf(event: AuditEventItem): string {
    return JSON.stringify(event.details ?? {});
  }

  hasDetails(event: AuditEventItem): boolean {
    return Object.keys(event.details ?? {}).length > 0;
  }

  isExpanded(event: AuditEventItem): boolean {
    return this.expanded.has(event.id);
  }

  onToggleRow(event: AuditEventItem): void {
    if (this.expanded.has(event.id)) {
      this.expanded.delete(event.id);
    } else {
      this.expanded.add(event.id);
    }
  }

  onRangePreset(preset: string): void {
    this.rangePreset = preset;
    if (preset !== AUDIT_CUSTOM_RANGE) {
      this.reload();
    }
  }

  onCustomRangeChange(): void {
    this.reload();
  }

  onActionChange(option: string): void {
    this.actionOption = option;
    this.reload();
  }

  onOutcomeChange(option: string): void {
    this.outcomeOption = option;
    this.reload();
  }

  onActorSearch(actorName: string): void {
    this.actorName = actorName;
    this.reload();
  }

  onQuerySearch(query: string): void {
    this.query = query;
    this.reload();
  }

  onPageSizeChange(option: string): void {
    this.pageSize = Number.parseInt(option, 10);
    this.reload();
  }

  onPageChange(pageNum: number): void {
    this.pageNum = pageNum;
    this.loadEvents();
  }

  onRetry(): void {
    this.loadEvents();
  }

  onExport(format: AuditExportFormat): void {
    if (this.exporting) {
      return;
    }

    this.exporting = format;
    this.auditLogService
      .fetchExport(this.currentFilter(), format, this.repoName)
      .pipe(
        finalize(() => {
          this.exporting = null;
        }),
      )
      .subscribe({
        next: (file) => saveBlob(file.blob, file.fileName),
        error: (error: HttpErrorResponse) => this.toastService.show(exportErrorMessage(error), 'error'),
      });
  }

  /** The filters as the API takes them; the preset's start is counted from now on every load. */
  currentFilter(): AuditLogFilter {
    const actions = auditActionsOfGroup(this.actionOption);
    const outcome = Object.keys(AUDIT_OUTCOME_LABELS).find(
      (key) => AUDIT_OUTCOME_LABELS[key] === this.outcomeOption,
    ) as AuditOutcome | undefined;
    const custom = this.rangePreset === AUDIT_CUSTOM_RANGE;

    return {
      q: this.query.trim() || undefined,
      actions: actions.length > 0 ? actions : undefined,
      actorName: this.actorName.trim() || undefined,
      outcome,
      from: custom ? localDateTimeToIso(this.customFrom) : auditRangeStart(this.rangePreset, new Date())?.toISOString(),
      to: custom ? localDateTimeToIso(this.customTo) : undefined,
    };
  }

  private reload(): void {
    this.pageNum = 0;
    this.loadEvents();
  }

  private loadEvents(): void {
    this.isLoading = true;
    this.hasError = false;
    this.auditLogService
      .fetchEvents(this.currentFilter(), this.pageNum, this.pageSize, this.repoName)
      .pipe(
        finalize(() => {
          this.isLoading = false;
        }),
      )
      .subscribe({
        next: (paged) => {
          this.events = paged.content ?? [];
          this.totalElements = paged.page?.totalElements ?? 0;
          this.totalPages = paged.page?.totalPages ?? 0;
        },
        error: () => {
          this.events = [];
          this.hasError = true;
        },
      });
  }
}

/** The problem's detail of a failed export (its body arrives as text when CSV was asked for), or a generic line. */
function exportErrorMessage(error: HttpErrorResponse): string {
  const body: unknown = error.error;

  if (typeof body === 'string') {
    try {
      const parsed = JSON.parse(body) as { detail?: string };
      if (parsed.detail) {
        return parsed.detail;
      }
    } catch {
      // Not a problem document; the generic line below.
    }
  }

  return problemOf(error)?.detail ?? "Couldn't export the audit log";
}
