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
import { NgClass } from '@angular/common';
import { Component, input, model, OnDestroy, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';

/** One suggestion: the value it puts in the field and an optional hint shown next to it. */
export interface SuggestOption {
  value: string;
  hint?: string;
}

const DEBOUNCE_MS = 200;
const BLUR_CLOSE_MS = 150;

let nextId = 0;

/**
 * A text field that suggests values as the user focuses it and types (RPS-2911, ported from Repsy Cloud RPS-2910), like the Add
 * Collaborators modal: focusing it lists the first matches, typing narrows them, and picking one
 * fills the field. Typing a value by hand still works; the suggestions only help.
 */
@Component({
  selector: 'app-suggest-input',
  imports: [FormsModule, NgClass],
  templateUrl: './suggest-input.component.html',
  host: { class: 'block' },
})
export class SuggestInputComponent implements OnDestroy {
  /** Looks up the suggestions for what is typed (an empty string on focus). */
  readonly search = input.required<(q: string) => Promise<SuggestOption[]>>();
  /** Values never suggested, such as the members already in the team. */
  readonly exclude = input<readonly string[]>([]);
  readonly placeholder = input('');
  readonly label = input('');
  readonly inputTestId = input('');
  readonly value = model('');

  readonly listId = `suggest-input-list-${nextId++}`;
  readonly options = signal<SuggestOption[]>([]);
  readonly isOpen = signal(false);
  readonly activeIndex = signal(-1);

  private debounceTimer: ReturnType<typeof setTimeout> | undefined;
  private blurTimer: ReturnType<typeof setTimeout> | undefined;
  private requestSeq = 0;

  optionId(index: number): string {
    return `${this.listId}-${index}`;
  }

  onFocus(): void {
    clearTimeout(this.blurTimer);
    this.isOpen.set(true);
    this.lookUp(this.value(), 0);
  }

  onInput(text: string): void {
    this.value.set(text);
    this.isOpen.set(true);
    this.lookUp(text, DEBOUNCE_MS);
  }

  onBlur(): void {
    // Late enough for a click on a suggestion to land first.
    this.blurTimer = setTimeout(() => this.close(), BLUR_CLOSE_MS);
  }

  onKeydown(event: KeyboardEvent): void {
    const count = this.options().length;
    if (!this.isOpen() || count === 0) {
      return;
    }
    if (event.key === 'ArrowDown') {
      event.preventDefault();
      this.activeIndex.set((this.activeIndex() + 1) % count);
    } else if (event.key === 'ArrowUp') {
      event.preventDefault();
      this.activeIndex.set(this.activeIndex() <= 0 ? count - 1 : this.activeIndex() - 1);
    } else if (event.key === 'Enter' && this.activeIndex() >= 0) {
      // Picks the highlighted suggestion instead of submitting the form.
      event.preventDefault();
      this.pick(this.options()[this.activeIndex()]);
    } else if (event.key === 'Escape') {
      event.preventDefault();
      this.close();
    }
  }

  pick(option: SuggestOption): void {
    this.value.set(option.value);
    this.close();
  }

  ngOnDestroy(): void {
    clearTimeout(this.debounceTimer);
    clearTimeout(this.blurTimer);
  }

  private close(): void {
    this.isOpen.set(false);
    this.activeIndex.set(-1);
  }

  private lookUp(text: string, delay: number): void {
    clearTimeout(this.debounceTimer);
    this.debounceTimer = setTimeout(() => {
      const seq = ++this.requestSeq;
      this.search()(text.trim())
        .then((found) => {
          // Only the answer to the latest lookup counts.
          if (seq !== this.requestSeq) {
            return;
          }
          const excluded = new Set(this.exclude());
          this.options.set(found.filter((option) => !excluded.has(option.value)));
          this.activeIndex.set(-1);
        })
        .catch(() => this.options.set([]));
    }, delay);
  }
}
