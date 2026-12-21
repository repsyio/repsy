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

import { SsoApi, SsoConnectionForm, SsoConnectionInfo, SsoProtocol, TeamsApi } from '../../../../generated/api';
import { DangerModalService } from '../../shared/components/modals/danger-modal/danger-modal.service';
import { ToastService } from '../../shared/components/toast/toast.service';
import { saveErrorOf, SsoSettingsComponent } from './sso-settings.component';

const INFO: SsoConnectionInfo = {
  id: '0193c1a0-0000-7000-8000-000000000001',
  protocol: SsoProtocol.Oidc,
  enabled: true,
  requireSso: false,
  issuer: 'https://idp.example.com',
  clientId: 'repsy',
  clientSecretSet: true,
  allowedDomains: ['example.com'],
  createdAt: '2026-12-18T10:00:00Z',
  updatedAt: '2026-12-18T10:00:00Z',
};

const problem = (status: number, code: string): HttpErrorResponse =>
  new HttpErrorResponse({ status, error: { status, code, detail: `detail of ${code}` } });

describe('SsoSettingsComponent', () => {
  let ssoApi: jasmine.SpyObj<SsoApi>;
  let toast: jasmine.SpyObj<ToastService>;
  let dangerModal: DangerModalService;
  let fixture: ComponentFixture<SsoSettingsComponent>;

  async function create(): Promise<void> {
    fixture = TestBed.createComponent(SsoSettingsComponent);
    fixture.detectChanges();
    await fixture.whenStable();
    fixture.detectChanges();
  }

  function query<T extends HTMLElement = HTMLElement>(testId: string): T | null {
    return fixture.nativeElement.querySelector(`[data-testid="${testId}"]`);
  }

  function queryAll(testId: string): HTMLElement[] {
    return Array.from(fixture.nativeElement.querySelectorAll(`[data-testid="${testId}"]`));
  }

  async function type(testId: string, value: string): Promise<void> {
    const input = query<HTMLInputElement>(testId)!;
    input.value = value;
    input.dispatchEvent(new Event('input'));
    fixture.detectChanges();
    await fixture.whenStable();
  }

  beforeEach(() => {
    ssoApi = jasmine.createSpyObj<SsoApi>('SsoApi', [
      'getSsoConnection',
      'saveSsoConnection',
      'deleteSsoConnection',
      'listSsoAccessRules',
    ]);
    ssoApi.listSsoAccessRules.and.returnValue(of([]) as never);
    const teamsApi = jasmine.createSpyObj<TeamsApi>('TeamsApi', ['listTeams']);
    teamsApi.listTeams.and.returnValue(of({ content: [] }) as never);
    ssoApi.getSsoConnection.and.returnValue(of(INFO) as never);
    ssoApi.saveSsoConnection.and.callFake(((form: SsoConnectionInfo) => of({ ...INFO, ...form })) as never);
    ssoApi.deleteSsoConnection.and.returnValue(of(null) as never);
    toast = jasmine.createSpyObj<ToastService>('ToastService', ['show']);
    TestBed.configureTestingModule({
      imports: [SsoSettingsComponent],
      providers: [
        { provide: SsoApi, useValue: ssoApi },
        { provide: TeamsApi, useValue: teamsApi },
        { provide: ToastService, useValue: toast },
      ],
    });
    dangerModal = TestBed.inject(DangerModalService);
  });

  it('shows a stored connection without its secret, with the redirect URI to copy', async () => {
    await create();

    expect(query('sso-state')!.textContent!.trim()).toBe('Enabled');
    expect(query<HTMLInputElement>('sso-issuer')!.value).toBe('https://idp.example.com');
    expect(query<HTMLInputElement>('sso-client-secret')!.value).toBe('');
    expect(query('sso-client-secret-state')!.textContent).toContain('A secret is saved');
    expect(query('sso-redirect-uri')!.textContent).toContain('/api/auth/sso/oidc/callback');
    expect(queryAll('sso-domain-name').map((chip) => chip.textContent)).toEqual(['example.com']);
    expect(query('sso-remove')).not.toBeNull();
  });

  it('offers an empty form when no connection is set up, without an error', async () => {
    ssoApi.getSsoConnection.and.returnValue(throwError(() => problem(404, 'ssoConnectionNotFound')));
    await create();

    expect(query('sso-state')!.textContent!.trim()).toBe('Not set up');
    expect(query('sso-domains-empty')).not.toBeNull();
    expect(query('sso-remove')).toBeNull();
    expect(toast.show).not.toHaveBeenCalled();
  });

  it('says so and offers to try again when the connection cannot be loaded', async () => {
    ssoApi.getSsoConnection.and.returnValue(throwError(() => problem(500, 'internalError')));
    await create();

    expect(query('sso-connection')).toBeNull();
    expect(query('sso-load-failed')).not.toBeNull();
    expect(toast.show).toHaveBeenCalledWith('The single sign-on settings could not be loaded', 'error');

    ssoApi.getSsoConnection.and.returnValue(of(INFO) as never);
    query('sso-retry')!.click();
    await fixture.whenStable();
    fixture.detectChanges();
    expect(query('sso-connection')).not.toBeNull();
  });

  it('adds a domain as a chip, normalized and only once, and removes it again', async () => {
    await create();

    await type('sso-domain-input', ' @Corp.Example ');
    query('sso-domain-add')!.click();
    fixture.detectChanges();
    expect(queryAll('sso-domain-name').map((chip) => chip.textContent)).toEqual(['example.com', 'corp.example']);

    await type('sso-domain-input', 'EXAMPLE.com');
    expect(query<HTMLButtonElement>('sso-domain-add')!.disabled).toBeTrue();

    queryAll('sso-domain-remove')[0].click();
    fixture.detectChanges();
    expect(queryAll('sso-domain-name').map((chip) => chip.textContent)).toEqual(['corp.example']);
    expect(ssoApi.saveSsoConnection).not.toHaveBeenCalled();
  });

  it('adds a domain with Enter without saving the form', async () => {
    await create();

    await type('sso-domain-input', 'corp.example');
    query('sso-domain-input')!.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter' }));
    fixture.detectChanges();

    expect(queryAll('sso-domain-name').length).toBe(2);
    expect(ssoApi.saveSsoConnection).not.toHaveBeenCalled();
  });

  it('warns about a public mail domain', async () => {
    await create();
    expect(query('sso-domains-free-mail')).toBeNull();

    await type('sso-domain-input', 'gmail.com');
    query('sso-domain-add')!.click();
    fixture.detectChanges();

    expect(query('sso-domains-free-mail')!.textContent).toContain('gmail.com is a public mail service');
  });

  it('saves the form with the domains, leaving the secret out unless one is typed', async () => {
    await create();

    await type('sso-domain-input', 'corp.example');
    query('sso-domain-add')!.click();
    query('sso-save')!.click();
    await fixture.whenStable();

    const [form, observe] = ssoApi.saveSsoConnection.calls.mostRecent().args as unknown[];
    expect(form).toEqual(
      jasmine.objectContaining({
        protocol: SsoProtocol.Oidc,
        clientSecret: undefined,
        allowedDomains: ['example.com', 'corp.example'],
      }),
    );
    expect(observe).toBe('body');
    expect(ssoApi.saveSsoConnection.calls.mostRecent().args[0]).not.toEqual(
      jasmine.objectContaining({ requireSso: jasmine.anything() }),
    );
    expect(toast.show).toHaveBeenCalledWith('Single sign-on saved', 'success');
  });

  it('explains a save the server cannot store for lack of its keys', async () => {
    ssoApi.saveSsoConnection.and.returnValue(throwError(() => problem(400, 'ssoEncryptKeyNotConfigured')));
    await create();

    query('sso-save')!.click();
    await fixture.whenStable();

    expect(toast.show).toHaveBeenCalledWith(saveErrorOf('ssoEncryptKeyNotConfigured')!, 'error');
  });

  it('shows the problem of any other refused save', async () => {
    ssoApi.saveSsoConnection.and.returnValue(throwError(() => problem(400, 'validationError')));
    await create();

    query('sso-save')!.click();
    await fixture.whenStable();

    expect(toast.show).toHaveBeenCalledWith('detail of validationError', 'error');
  });

  it('shows the SAML fields when SAML is picked', async () => {
    await create();

    const saml = query<HTMLInputElement>('radio-option-SAML')!;
    saml.click();
    fixture.detectChanges();

    expect(query('sso-issuer')).toBeNull();
    expect(query('sso-idp-metadata-url')).not.toBeNull();
    expect(query('sso-saml-sp-note')).not.toBeNull();
  });

  it('removes the connection only after the danger modal is confirmed', async () => {
    await create();

    query('sso-remove')!.click();
    expect(ssoApi.deleteSsoConnection).not.toHaveBeenCalled();
    expect(dangerModal.modal!.title).toBe('Remove the single sign-on of this instance?');

    ssoApi.getSsoConnection.and.returnValue(throwError(() => problem(404, 'ssoConnectionNotFound')));
    dangerModal.call();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(ssoApi.deleteSsoConnection).toHaveBeenCalled();
    expect(toast.show).toHaveBeenCalledWith('Single sign-on removed', 'success');
    expect(query('sso-state')!.textContent!.trim()).toBe('Not set up');
  });

  it('offers the test sign-in link of a saved OIDC connection that is on', async () => {
    await create();

    expect(query('sso-test-sign-in')!.textContent).toContain('/api/auth/sso/start');
  });

  it('offers no test sign-in for a connection that is off, or not saved yet', async () => {
    ssoApi.getSsoConnection.and.returnValue(of({ ...INFO, enabled: false }) as never);
    await create();
    expect(query('sso-test-sign-in')).toBeNull();

    ssoApi.getSsoConnection.and.returnValue(throwError(() => problem(404, 'ssoConnectionNotFound')));
    await create();
    expect(query('sso-test-sign-in')).toBeNull();
  });

  it('names the missing environment of each protocol', () => {
    expect(saveErrorOf('ssoEncryptKeyNotConfigured')).toContain('SSO_ENCRYPT_KEY');
    expect(saveErrorOf('ssoSamlNotConfigured')).toContain('SSO_SAML_SP_KEY');
    expect(saveErrorOf('validationError')).toBeNull();
  });

  it('names the break-glass ADMIN and SSO_DISABLED in their refusals', () => {
    expect(saveErrorOf('ssoLastLocalAdmin')).toContain('ADMIN with a password');
    expect(saveErrorOf('ssoDisabledByEnvironment')).toContain('SSO_DISABLED');
  });

  it('keeps the reason of a refused save on the page', async () => {
    ssoApi.saveSsoConnection.and.returnValue(throwError(() => problem(409, 'ssoDisabledByEnvironment')));
    await create();

    query('sso-save')!.click();
    await fixture.whenStable();
    fixture.detectChanges();

    expect(query('sso-save-error')!.textContent).toContain('SSO_DISABLED');
  });

  describe('Require SSO', () => {
    const sentForm = (): SsoConnectionForm => ssoApi.saveSsoConnection.calls.mostRecent().args[0];

    it('shows the access rules and the Require SSO section only for a saved connection', async () => {
      ssoApi.getSsoConnection.and.returnValue(throwError(() => problem(404, 'ssoConnectionNotFound')));
      await create();

      expect(query('sso-require')).toBeNull();
      expect(query('sso-access-rules')).toBeNull();
    });

    it('requires SSO only once the confirmation is accepted, sending the stored connection', async () => {
      await create();
      expect(query('sso-require-state')!.textContent!.trim()).toBe('Optional');
      await type('sso-issuer', 'https://unsaved.example.com');

      query('sso-require-on')!.click();

      expect(dangerModal.modal!.message).toContain('break-glass');
      expect(dangerModal.modal!.message).toContain('SSO_DISABLED=true');
      expect(ssoApi.saveSsoConnection).not.toHaveBeenCalled();

      dangerModal.call();
      await fixture.whenStable();
      fixture.detectChanges();

      expect(sentForm().requireSso).toBeTrue();
      expect(sentForm().issuer).toBe('https://idp.example.com');
      expect(sentForm().clientSecret).toBeUndefined();
      expect(query('sso-require-state')!.textContent!.trim()).toBe('Required');
      expect(toast.show).toHaveBeenCalledWith('Single sign-on is now required', 'success');
    });

    it('stops requiring SSO without a confirmation', async () => {
      ssoApi.getSsoConnection.and.returnValue(of({ ...INFO, requireSso: true }) as never);
      await create();

      query('sso-require-off')!.click();
      await fixture.whenStable();
      fixture.detectChanges();

      expect(dangerModal.modal).toBeFalsy();
      expect(sentForm().requireSso).toBeFalse();
      expect(query('sso-require-state')!.textContent!.trim()).toBe('Optional');
    });

    it('explains on the page that it needs an ADMIN with a password', async () => {
      ssoApi.saveSsoConnection.and.returnValue(throwError(() => problem(409, 'ssoLastLocalAdmin')));
      await create();

      query('sso-require-on')!.click();
      dangerModal.call();
      await fixture.whenStable();
      fixture.detectChanges();

      expect(query('sso-require-error')!.textContent).toContain('Give an ADMIN a password first');
      expect(query('sso-require-state')!.textContent!.trim()).toBe('Optional');
    });

    it('cannot be required while the connection is off', async () => {
      ssoApi.getSsoConnection.and.returnValue(of({ ...INFO, enabled: false }) as never);
      await create();

      expect(query<HTMLButtonElement>('sso-require-on')!.disabled).toBeTrue();
      expect(query('sso-require-needs-enabled')).not.toBeNull();
    });

    it('says that a stored Require SSO waits for the connection to be on', async () => {
      ssoApi.getSsoConnection.and.returnValue(of({ ...INFO, enabled: false, requireSso: true }) as never);
      await create();

      expect(query('sso-require-inactive')).not.toBeNull();
    });
  });
});
