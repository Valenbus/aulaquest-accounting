import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ComponentFixture, TestBed } from '@angular/core/testing';

import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { HttpGenericService } from '../../../../core/http';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';
import { LIFE_OUTCOME_RETRY_MS } from '../../../challenges/data-access/attempt-life-outcome.service';
import { AttemptLifeComponent } from './attempt-life.component';

const LIFE_OUTCOME_URL = '/api/engine-challenge/attempts/att-1/life-outcome';

describe('AttemptLifeComponent', () => {
  let fixture: ComponentFixture<AttemptLifeComponent>;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      imports: [AttemptLifeComponent],
      providers: [
        provideSpanishI18n(),
        provideHttpClient(),
        provideHttpClientTesting(),
        HttpGenericService,
      ],
    });
    http = TestBed.inject(HttpTestingController);
    fixture = TestBed.createComponent(AttemptLifeComponent);
  });

  afterEach(() => {
    http.verify();
    vi.useRealTimers();
  });

  function render(ready: boolean): void {
    fixture.componentRef.setInput('courseId', 'c-1');
    fixture.componentRef.setInput('attemptId', 'att-1');
    fixture.componentRef.setInput('ready', ready);
    fixture.detectChanges();
  }

  async function flushLifeOutcome(body: Record<string, unknown>): Promise<void> {
    http.expectOne(req => req.url === LIFE_OUTCOME_URL).flush(body);
    await Promise.resolve();
    fixture.detectChanges();
  }

  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;
  const text = (): string => host().textContent?.replace(/\s+/g, ' ').trim() ?? '';

  it('shows the current course balance in the summary alongside the confirmed outcome', async () => {
    fixture.componentRef.setInput('summary', true);
    render(true);
    http
      .expectOne('/api/accounting/courses/c-1/accounts/me')
      .flush({ currentLives: 3, maxLives: 5 });
    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_LOSS',
      life_delta: -1,
      reason: 'ATTEMPT_FAILED',
      result_revision: 1,
      confirmed_at: '2026-10-30T07:45:54Z',
    });
    expect(host().querySelector('.life-value')?.textContent?.trim()).toBe('3 / 5');
    expect(text()).toContain('Perdiste 1 vida');
  });

  it('loads the reviewed student account in staff mode, not the staff account', async () => {
    fixture.componentRef.setInput('summary', true);
    fixture.componentRef.setInput('inline', true);
    fixture.componentRef.setInput('staffView', true);
    fixture.componentRef.setInput('studentId', 's-1');
    render(true);
    http.expectNone('/api/accounting/courses/c-1/accounts/me');
    http
      .expectOne('/api/accounting/courses/c-1/accounts/s-1')
      .flush({ currentLives: 3, maxLives: 5 });
    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_NO_LOSS',
      life_delta: 0,
      reason: 'NO_LIFE_AT_STAKE',
      result_revision: 1,
      confirmed_at: '2026-10-30T07:45:54Z',
    });
    expect(text()).toContain('+1');
    expect(text()).toContain('No perdió vidas');
  });

  it('shows the course balance and the life outcome in the inline summary', async () => {
    fixture.componentRef.setInput('summary', true);
    fixture.componentRef.setInput('inline', true);
    fixture.componentRef.setInput('inlineBalance', true);
    render(true);
    http
      .expectOne('/api/accounting/courses/c-1/accounts/me')
      .flush({ currentLives: 3, maxLives: 5 });
    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_LOSS',
      life_delta: -1,
      reason: 'ATTEMPT_FAILED',
      result_revision: 1,
      confirmed_at: '2026-10-30T07:45:54Z',
    });
    expect(host().querySelector('.life-inline-value')?.textContent?.trim()).toBe('3 / 5');
    expect(host().querySelector('.life-inline-hint')?.textContent).toContain('Perdiste 1 vida');
  });

  it('shows only the current lives when the balance goes without its maximum', async () => {
    fixture.componentRef.setInput('summary', true);
    fixture.componentRef.setInput('inline', true);
    fixture.componentRef.setInput('inlineBalance', true);
    fixture.componentRef.setInput('balanceWithoutMax', true);
    render(true);
    http
      .expectOne('/api/accounting/courses/c-1/accounts/me')
      .flush({ currentLives: 3, maxLives: 5 });
    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_LOSS',
      life_delta: -1,
      reason: 'ATTEMPT_FAILED',
      result_revision: 1,
      confirmed_at: '2026-10-30T07:45:54Z',
    });

    expect(host().querySelector('.life-inline-value')?.textContent?.trim()).toBe('3');
  });

  it('says the attempt recovered lives when the delta is positive', async () => {
    fixture.componentRef.setInput('summary', true);
    fixture.componentRef.setInput('inline', true);
    fixture.componentRef.setInput('inlineBalance', true);
    render(true);
    http
      .expectOne('/api/accounting/courses/c-1/accounts/me')
      .flush({ currentLives: 4, maxLives: 5 });
    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_NO_LOSS',
      life_delta: 1,
      reason: 'RECOVERED',
      result_revision: 1,
      confirmed_at: '2026-10-30T07:45:54Z',
    });
    expect(host().querySelector('.life-inline-value')?.textContent?.trim()).toBe('4 / 5');
    expect(host().querySelector('.life-inline-hint')?.textContent).toContain('Ganaste vidas');
  });

  it('does not fall back to the staff account when the student is unknown', async () => {
    fixture.componentRef.setInput('summary', true);
    fixture.componentRef.setInput('staffView', true);
    render(true);
    http.expectNone(req => req.url.startsWith('/api/accounting/'));
    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_NO_LOSS',
      life_delta: 0,
      reason: 'NO_LIFE_AT_STAKE',
      result_revision: 1,
      confirmed_at: '2026-10-30T07:45:54Z',
    });
  });

  it('shows a local error and retry for a 503 Accounting account failure while keeping Motor result visible, and recovers on retry', async () => {
    fixture.componentRef.setInput('summary', true);
    render(true);

    http
      .expectOne('/api/accounting/courses/c-1/accounts/me')
      .flush(null, { status: 503, statusText: 'Service Unavailable' });
    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_LOSS',
      life_delta: -1,
      reason: 'ATTEMPT_FAILED',
      result_revision: 1,
      confirmed_at: '2026-10-30T07:45:54Z',
    });

    expect(host().querySelector('.life-value')?.textContent?.trim()).toBe('—');
    expect(text()).toContain('Perdiste 1 vida');
    const errorEl = host().querySelector('.account-error[role="alert"]');
    expect(errorEl?.textContent).toContain('No pudimos cargar tus vidas actuales.');

    const retryButton = errorEl?.querySelector<HTMLButtonElement>('generic-button button');
    expect(retryButton).not.toBeNull();
    retryButton?.click();
    fixture.detectChanges();

    http
      .expectOne('/api/accounting/courses/c-1/accounts/me')
      .flush({ currentLives: 4, maxLives: 5 });
    http.expectNone(req => req.url === LIFE_OUTCOME_URL);
    await Promise.resolve();
    fixture.detectChanges();

    expect(host().querySelector('.account-error')).toBeNull();
    expect(host().querySelector('.life-value')?.textContent?.trim()).toBe('4 / 5');
    expect(text()).toContain('Perdiste 1 vida');
  });

  it('renders nothing and reads nothing before the result', () => {
    render(false);

    expect(text()).toBe('');
    http.expectNone(req => req.url === LIFE_OUTCOME_URL);
  });

  it('says the attempt cost a life when Motor confirms CONFIRMED_LOSS with negative life_delta', async () => {
    render(true);

    expect(host().querySelector('[role="status"]')?.getAttribute('aria-label')).toBe(
      'Revisando si el intento te costó una vida',
    );
    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_LOSS',
      life_delta: -1,
      reason: 'ATTEMPT_FAILED',
      result_revision: 1,
      confirmed_at: '2026-10-30T07:45:54Z',
    });

    expect(text()).toContain('Perdiste 1 vida');
    expect(text()).toContain('−1');
  });

  it('says no life was lost when FAILED without hold or rewards_suppressed confirms zero delta', async () => {
    fixture.componentRef.setInput('approved', false);
    render(true);

    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_NO_LOSS',
      life_delta: 0,
      reason: 'REWARDS_SUPPRESSED',
      result_revision: 1,
      confirmed_at: '2026-10-30T07:45:54Z',
    });

    expect(text()).toContain('No perdiste vidas');
    expect(text()).toContain('0');
  });

  it('never infers kept lives from approved=true or old completedAt without explicit confirmation', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval'] });
    fixture.componentRef.setInput('approved', true);
    fixture.componentRef.setInput('startedAt', '2026-09-01T10:00:00Z');
    fixture.componentRef.setInput('completedAt', '2026-09-01T11:00:00Z');
    render(true);

    expect(text()).not.toContain('No perdiste vidas');
    expect(host().querySelector('[role="status"]')?.getAttribute('aria-label')).toBe(
      'Revisando si el intento te costó una vida',
    );

    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'PENDING',
      life_delta: null,
      reason: 'HOLD_IN_FLIGHT',
      result_revision: 1,
      confirmed_at: null,
    });

    expect(text()).not.toContain('No perdiste vidas');

    vi.advanceTimersByTime(LIFE_OUTCOME_RETRY_MS[1]);
    fixture.detectChanges();
    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_NO_LOSS',
      life_delta: 0,
      reason: 'PASSED',
      result_revision: 1,
      confirmed_at: '2026-09-01T11:00:02Z',
    });

    expect(text()).toContain('No perdiste vidas');
  });

  it('says it could not check the life when the endpoint fails or returns 404, and recovers on retry()', async () => {
    render(true);
    http
      .expectOne(req => req.url === LIFE_OUTCOME_URL)
      .flush(null, { status: 500, statusText: 'Server Error' });
    await Promise.resolve();
    fixture.detectChanges();

    expect(host().querySelector('generic-skeleton')).toBeNull();
    expect(text()).toContain('No pudimos revisar si el intento te costó una vida');
    expect(text()).toContain('—');

    fixture.componentInstance.retry();
    fixture.detectChanges();
    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_NO_LOSS',
      life_delta: 0,
      reason: 'NO_HOLD',
      result_revision: 1,
      confirmed_at: '2026-10-30T07:46:00Z',
    });

    expect(text()).toContain('No perdiste vidas');
  });

  it('resolves to unknown when PENDING retries time out without inferring kept lives', async () => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval'] });
    render(true);

    for (const wait of LIFE_OUTCOME_RETRY_MS) {
      if (wait > 0) {
        vi.advanceTimersByTime(wait);
        fixture.detectChanges();
      }
      await flushLifeOutcome({
        attempt_id: 'att-1',
        status: 'PENDING',
        life_delta: null,
        reason: null,
        result_revision: 1,
        confirmed_at: null,
      });
    }

    expect(text()).not.toContain('No perdiste vidas');
    expect(text()).toContain('No pudimos revisar si el intento te costó una vida');
    expect(text()).toContain('—');
  });

  it('rejects contradictory delta or stale revision as unknown instead of trusting partial data', async () => {
    fixture.componentRef.setInput('expectedRevision', 2);
    render(true);

    await flushLifeOutcome({
      attempt_id: 'att-1',
      status: 'CONFIRMED_NO_LOSS',
      life_delta: -1,
      reason: 'INVALID',
      result_revision: 2,
      confirmed_at: '2026-10-30T07:45:54Z',
    });

    expect(text()).not.toContain('No perdiste vidas');
    expect(text()).not.toContain('Perdiste 1 vida');
    expect(text()).toContain('No pudimos revisar si el intento te costó una vida');
  });

  it('uses accountNow when provided without requesting /accounts/me', () => {
    fixture.componentRef.setInput('summary', true);
    fixture.componentRef.setInput('lifeOutcome', {
      kind: 'confirmed',
      attemptId: 'att-1',
      status: 'CONFIRMED_NO_LOSS',
      outcome: 'no-loss',
      lifeDelta: 0,
      reason: 'NO_HOLD',
      resultRevision: 1,
      confirmedAt: null,
    });
    fixture.componentRef.setInput('accountNow', {
      observedAt: '2026-10-30T07:45:54Z',
      currentLives: 4,
      reservedLives: 0,
      maxLives: 5,
      totalBalance: 120,
    });
    render(true);

    http.expectNone('/api/accounting/courses/c-1/accounts/me');
    http.expectNone(req => req.url === LIFE_OUTCOME_URL);
    expect(host().querySelector('.life-value')?.textContent?.trim()).toBe('4 / 5');
    expect(text()).toContain('No perdiste vidas');
  });
});
