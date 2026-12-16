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

import { Component } from '@angular/core';
import { TestBed } from '@angular/core/testing';

import { renderComponent } from '../../../pages/repository/testing/render-spec-helpers';
import { SelectorComponent } from './selector.component';

describe('SelectorComponent', () => {
  const OPTIONS = ['all packages', 'snapshots', 'releases'];

  it('opens its menu and reports the chosen option', async () => {
    const { el, fixture } = await renderComponent(SelectorComponent, [], {
      options: OPTIONS,
      selectedOption: 'all packages',
    });
    const chosen: string[] = [];
    fixture.componentInstance.choose.subscribe((option) => chosen.push(option));

    el.querySelector<HTMLButtonElement>('[data-testid="selector-toggle"]').click();
    fixture.detectChanges();
    el.querySelector<HTMLButtonElement>('[data-testid="selector-option-snapshots"]').click();

    expect(chosen).toEqual(['snapshots']);
    expect(fixture.componentInstance.selectedOption).toBe('snapshots');
  });

  it('does not open while it is disabled (RPS-1618)', async () => {
    const { el, fixture } = await renderComponent(SelectorComponent, [], {
      options: OPTIONS,
      selectedOption: 'all packages',
      disabled: true,
    });
    const button = el.querySelector<HTMLButtonElement>('[data-testid="selector-toggle"]');

    button.click();
    fixture.detectChanges();

    expect(button.disabled).toBeTrue();
    expect(el.querySelector('[data-testid="selector-menu"]')).toBeNull();
  });

  it('lets the click on its toggle reach the document, so an open row menu closes, and still toggles (RPS-1565)', async () => {
    const { el, fixture } = await renderComponent(SelectorComponent, [], {
      options: OPTIONS,
      selectedOption: 'all packages',
    });
    const toggle = el.querySelector<HTMLButtonElement>('[data-testid="selector-toggle"]');
    const menu = () => el.querySelector('[data-testid="selector-menu"]');
    const click = new MouseEvent('click', { bubbles: true, cancelable: true });
    const stop = spyOn(click, 'stopPropagation').and.callThrough();
    const reachedDocument = jasmine.createSpy('documentClick');
    document.addEventListener('click', reachedDocument);

    try {
      toggle.dispatchEvent(click);
    } finally {
      document.removeEventListener('click', reachedDocument);
    }
    fixture.detectChanges();

    expect(stop).not.toHaveBeenCalled();
    expect(reachedDocument).toHaveBeenCalledTimes(1);
    expect(menu()).not.toBeNull();

    toggle.click();
    fixture.detectChanges();
    expect(menu()).toBeNull();
  });
});

// RPS-2914 (ported from Repsy Cloud): the panel's content clips what overflows it, so a selector in the last row of a
// page opens its menu upwards.
@Component({
  imports: [SelectorComponent],
  template: `
    <div [style.height.px]="height" style="overflow: hidden; display: flex; flex-direction: column">
      <div [style.height.px]="spacer"></div>
      <app-selector [options]="['READ', 'WRITE', 'MANAGE']" selectedOption="READ" />
    </div>
  `,
})
class ClippingHostComponent {
  height = 400;
  spacer = 360;
}

function openIn(height: number, spacer: number): HTMLElement {
  TestBed.configureTestingModule({ imports: [ClippingHostComponent] });
  const fixture = TestBed.createComponent(ClippingHostComponent);
  fixture.componentInstance.height = height;
  fixture.componentInstance.spacer = spacer;
  fixture.detectChanges();
  document.body.appendChild(fixture.nativeElement);
  (fixture.nativeElement.querySelector('[data-testid="selector-toggle"]') as HTMLButtonElement).click();
  fixture.detectChanges();
  return fixture.nativeElement.querySelector('[data-testid="selector-menu"]') as HTMLElement;
}

describe('SelectorComponent menu direction', () => {
  afterEach(() => document.querySelectorAll('[ng-version]').forEach((element) => element.remove()));

  it('opens the menu upwards when the clipping container has no room below the toggle', () => {
    const menu = openIn(400, 360);

    expect(menu.hasAttribute('data-opens-up')).toBeTrue();
    expect(menu.classList).toContain('bottom-[44px]');
  });

  it('opens the menu downwards when it fits', () => {
    const menu = openIn(1000, 0);

    expect(menu.hasAttribute('data-opens-up')).toBeFalse();
    expect(menu.classList).toContain('top-[44px]');
  });
});
