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
import { Component, signal } from '@angular/core';
import { ComponentFixture, fakeAsync, flush, TestBed, tick } from '@angular/core/testing';

import { SuggestInputComponent, SuggestOption } from './suggest-input.component';

const ALL: SuggestOption[] = [
  { value: 'alice', hint: 'owner' },
  { value: 'bob', hint: 'member' },
  { value: 'carol', hint: 'member' },
];

@Component({
  imports: [SuggestInputComponent],
  template: `<app-suggest-input inputTestId="field" [search]="search" [exclude]="exclude()" [(value)]="value" />`,
})
class HostComponent {
  readonly exclude = signal<string[]>([]);
  value = '';
  readonly queries: string[] = [];
  readonly search = (q: string): Promise<SuggestOption[]> => {
    this.queries.push(q);
    return Promise.resolve(ALL.filter((option) => option.value.includes(q)));
  };
}

function setUp(): { fixture: ComponentFixture<HostComponent>; host: HostComponent; input: HTMLInputElement } {
  TestBed.configureTestingModule({ imports: [HostComponent] });
  const fixture = TestBed.createComponent(HostComponent);
  fixture.detectChanges();
  const input = fixture.nativeElement.querySelector('[data-testid="field"]') as HTMLInputElement;
  return { fixture, host: fixture.componentInstance, input };
}

function optionTexts(fixture: ComponentFixture<HostComponent>): string[] {
  return Array.from(
    (fixture.nativeElement as HTMLElement).querySelectorAll('[data-testid="suggest-input-option"] span:first-child'),
  ).map((element) => element.textContent?.trim() ?? '');
}

function type(fixture: ComponentFixture<HostComponent>, input: HTMLInputElement, text: string): void {
  input.value = text;
  input.dispatchEvent(new Event('input'));
  tick(200);
  fixture.detectChanges();
}

function key(fixture: ComponentFixture<HostComponent>, input: HTMLInputElement, name: string): void {
  input.dispatchEvent(new KeyboardEvent('keydown', { key: name, cancelable: true }));
  fixture.detectChanges();
}

describe('SuggestInputComponent', () => {
  it('lists the first suggestions as soon as the field gets the focus', fakeAsync(() => {
    const { fixture, host, input } = setUp();

    input.dispatchEvent(new Event('focus'));
    tick();
    fixture.detectChanges();

    expect(host.queries).toEqual(['']);
    expect(optionTexts(fixture)).toEqual(['alice', 'bob', 'carol']);
  }));

  it('narrows the suggestions to what is typed', fakeAsync(() => {
    const { fixture, input } = setUp();

    input.dispatchEvent(new Event('focus'));
    tick();
    type(fixture, input, 'ar');

    expect(optionTexts(fixture)).toEqual(['carol']);
  }));

  it('waits until the typing pauses before it looks up', fakeAsync(() => {
    const { fixture, host, input } = setUp();

    input.value = 'a';
    input.dispatchEvent(new Event('input'));
    input.value = 'al';
    input.dispatchEvent(new Event('input'));
    tick(200);
    fixture.detectChanges();

    expect(host.queries).toEqual(['al']);
  }));

  it('leaves the excluded values out', fakeAsync(() => {
    const { fixture, host, input } = setUp();
    host.exclude.set(['bob']);
    fixture.detectChanges();

    input.dispatchEvent(new Event('focus'));
    tick();
    fixture.detectChanges();

    expect(optionTexts(fixture)).toEqual(['alice', 'carol']);
  }));

  it('fills the field with a picked suggestion and closes the list', fakeAsync(() => {
    const { fixture, host, input } = setUp();

    input.dispatchEvent(new Event('focus'));
    tick();
    fixture.detectChanges();
    const bob = (fixture.nativeElement as HTMLElement).querySelectorAll('[data-testid="suggest-input-option"]')[1];
    bob.dispatchEvent(new MouseEvent('mousedown', { cancelable: true }));
    fixture.detectChanges();
    flush();

    expect(host.value).toBe('bob');
    expect(optionTexts(fixture)).toEqual([]);
  }));

  it('picks the highlighted suggestion with the arrow keys and Enter', fakeAsync(() => {
    const { fixture, host, input } = setUp();

    input.dispatchEvent(new Event('focus'));
    tick();
    fixture.detectChanges();
    key(fixture, input, 'ArrowDown');
    key(fixture, input, 'ArrowDown');
    key(fixture, input, 'Enter');
    flush();

    expect(host.value).toBe('bob');
  }));

  it('leaves Enter to the form when no suggestion is highlighted', fakeAsync(() => {
    const { fixture, input } = setUp();

    input.dispatchEvent(new Event('focus'));
    tick();
    fixture.detectChanges();
    const enter = new KeyboardEvent('keydown', { key: 'Enter', cancelable: true });
    input.dispatchEvent(enter);

    expect(enter.defaultPrevented).toBeFalse();
    flush();
  }));

  it('closes the list on Escape', fakeAsync(() => {
    const { fixture, input } = setUp();

    input.dispatchEvent(new Event('focus'));
    tick();
    fixture.detectChanges();
    key(fixture, input, 'Escape');

    expect(optionTexts(fixture)).toEqual([]);
    flush();
  }));

  it('keeps a value typed by hand', fakeAsync(() => {
    const { fixture, host, input } = setUp();

    type(fixture, input, 'dave');

    expect(host.value).toBe('dave');
    flush();
  }));
});
