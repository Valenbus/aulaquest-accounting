import { ComponentFixture, TestBed } from '@angular/core/testing';

import { provideFakeI18n } from '../../../../core/i18n/i18n-testing';
import { StaffEconomyTotalsComponent } from './staff-economy-totals.component';

describe('StaffEconomyTotalsComponent', () => {
  let fixture: ComponentFixture<StaffEconomyTotalsComponent>;

  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;
  /** Each figure as its label and value, in reading order. */
  const figures = (): string[] =>
    Array.from(host().querySelectorAll('.totals li')).map(
      li => li.textContent?.replace(/\s+/g, ' ').trim() ?? '',
    );

  async function render(inputs: {
    movements: number | null;
    earned: number | null;
    spent: number | null;
    balance?: number | null;
    failed?: boolean;
  }): Promise<void> {
    await TestBed.configureTestingModule({
      imports: [StaffEconomyTotalsComponent],
      providers: [provideFakeI18n()],
    }).compileComponents();
    fixture = TestBed.createComponent(StaffEconomyTotalsComponent);
    fixture.componentRef.setInput('movements', inputs.movements);
    fixture.componentRef.setInput('earned', inputs.earned);
    fixture.componentRef.setInput('spent', inputs.spent);
    fixture.componentRef.setInput('failed', inputs.failed ?? false);
    if ('balance' in inputs) fixture.componentRef.setInput('balance', inputs.balance);
    await fixture.whenStable();
  }

  it('shows the movements, the credited and used coins and their net, each with its sign', async () => {
    await render({ movements: 237, earned: 21050, spent: 5448 });
    expect(figures()).toEqual([
      'accounting.staffEconomy.totals.movements 237',
      'accounting.staffEconomy.totals.earned +21.050',
      'accounting.staffEconomy.totals.spent −5.448',
      'accounting.staffEconomy.totals.net +15.602',
    ]);
  });

  it('shows no balance unless it is given', async () => {
    await render({ movements: 1, earned: 0, spent: 0 });
    expect(figures().some(figure => figure.includes('totals.balance'))).toBe(false);
  });

  it('shows the balance of a student first, without a sign, and a dash when it is not known', async () => {
    await render({ movements: 2, earned: 10, spent: 1500, balance: 1520 });
    expect(figures()[0]).toBe('accounting.staffEconomy.totals.balance 1.520');
    expect(figures().length).toBe(5);

    fixture.componentRef.setInput('balance', null);
    await fixture.whenStable();
    expect(figures()[0]).toBe('accounting.staffEconomy.totals.balance —');
  });

  it('signs a negative net', async () => {
    await render({ movements: 3, earned: 10, spent: 40 });
    expect(figures()[3]).toContain('−30');
  });

  it('reads a dash, never 0, for a figure it does not have', async () => {
    await render({ movements: null, earned: null, spent: 5 });
    expect(figures().map(figure => figure.split(' ').pop())).toEqual(['—', '—', '−5', '—']);
  });

  it('shows the notice instead of the figures when the summary failed, and retries', async () => {
    await render({ movements: 237, earned: 1, spent: 2, failed: true });
    expect(host().querySelector('.totals')).toBeNull();
    expect(host().querySelector('generic-callout')).not.toBeNull();

    let retries = 0;
    fixture.componentInstance.retry.subscribe(() => retries++);
    host().querySelector<HTMLButtonElement>('generic-callout generic-button button')?.click();
    expect(retries).toBe(1);
  });
});
