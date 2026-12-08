import { ComponentFixture, TestBed } from '@angular/core/testing';

import { provideFakeI18n } from '../../../../core/i18n/i18n-testing';
import { CoinGrantConfirmComponent } from './coin-grant-confirm.component';

describe('CoinGrantConfirmComponent', () => {
  let fixture: ComponentFixture<CoinGrantConfirmComponent>;
  const body = (): string => document.body.textContent ?? '';

  async function render(mode: 'credit' | 'debit'): Promise<void> {
    await TestBed.configureTestingModule({
      imports: [CoinGrantConfirmComponent],
      providers: [provideFakeI18n()],
    }).compileComponents();
    fixture = TestBed.createComponent(CoinGrantConfirmComponent);
    fixture.componentRef.setInput('open', true);
    fixture.componentRef.setInput('mode', mode);
    fixture.componentRef.setInput('message', 'Se acreditan 10 monedas: ' + 'a'.repeat(200));
    await fixture.whenStable();
  }

  afterEach(() => fixture?.destroy());

  it('asks with the texts of the mode and the message as written', async () => {
    await render('credit');
    expect(body()).toContain('accounting.coinAdjustment.confirm.title.credit');
    expect(body()).toContain('accounting.coinAdjustment.submit.credit');
    expect(body()).toContain('a'.repeat(200));
  });

  it('wraps a long reason inside the modal instead of widening it', async () => {
    await render('credit');
    const modal = (fixture.nativeElement as HTMLElement).querySelector('generic-confirm-modal')!;
    expect(getComputedStyle(modal).overflowWrap).toBe('anywhere');
  });

  const button = (key: string): HTMLButtonElement | undefined =>
    [...document.body.querySelectorAll<HTMLButtonElement>('generic-confirm-modal button')].find(
      element => element.textContent?.includes(key),
    );

  it('tells the host it was confirmed', async () => {
    await render('debit');
    let confirmed = 0;
    fixture.componentInstance.confirmed.subscribe(() => confirmed++);
    button('accounting.coinAdjustment.submit.debit')?.click();
    expect(confirmed).toBe(1);
  });

  it('tells the host it went back', async () => {
    await render('credit');
    let cancelled = 0;
    fixture.componentInstance.cancelled.subscribe(() => cancelled++);
    button('accounting.coinAdjustment.confirm.back')?.click();
    expect(cancelled).toBe(1);
  });
});
