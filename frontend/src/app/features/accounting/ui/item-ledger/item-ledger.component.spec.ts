import { ComponentFixture, TestBed } from '@angular/core/testing';
import { beforeEach, describe, expect, it, vi } from 'vitest';

import { provideFakeI18n } from '../../../../core/i18n/i18n-testing';
import type { WalletMovement } from '../../data-access/accounting-movements';
import { ITEM_LEDGER_ROWS, ItemLedgerComponent } from './item-ledger.component';

const PURCHASE: WalletMovement = {
  id: 'm-1',
  resource: 'items',
  amount: 1,
  title: 'Compra en la tienda: Escudo',
  auction: false,
  reversed: false,
  orderId: 'o-1',
  item: {
    id: 'm-1',
    kindKey: 'accounting.itemLedger.kinds.ACQUIRED',
    purchase: true,
    itemName: 'Escudo',
    art: { kind: 'shield', tier: 2 },
    amount: 1,
    unit: 'unit',
    orderId: 'o-1',
    usesLeft: 2,
    maxUses: 2,
    occurredAt: new Date('2026-10-27T10:15:00Z'),
  },
  occurredAt: new Date('2026-10-27T10:15:00Z'),
};

describe('ItemLedgerComponent', () => {
  let fixture: ComponentFixture<ItemLedgerComponent>;
  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;

  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideFakeI18n()] });
    fixture = TestBed.createComponent(ItemLedgerComponent);
    fixture.componentRef.setInput('entries', [PURCHASE]);
  });

  it('lists each movement with the sprite of its item, what happened and the signed change', async () => {
    await fixture.whenStable();
    expect(host().querySelector('.name')?.textContent).toContain('Escudo');
    expect(host().querySelector('.ico generic-item-icon')).not.toBeNull();
    expect(host().querySelector('.amount')?.textContent).toContain('+1');
    expect(host().querySelector('app-resource-amount .amount')?.classList).toContain('up');
  });

  it('draws a spent charge with a minus sign and down tone, and says it to a screen reader', async () => {
    fixture.componentRef.setInput('entries', [
      {
        ...PURCHASE,
        amount: -1,
        item: { ...PURCHASE.item!, amount: -1, unit: 'use' },
      },
    ]);
    await fixture.whenStable();
    expect(host().querySelector('.amount')?.textContent).toContain('−1');
    expect(host().querySelector('app-resource-amount .amount')?.classList).toContain('down');
    expect(host().querySelector('.amount .tpi-sr-only')?.textContent).toContain(
      'accounting.itemLedger.units.useOne',
    );
  });

  it('lists the five latest movements only, so the panel stays short', async () => {
    const many = Array.from({ length: 14 }, (_, index) => ({ ...PURCHASE, id: `m-${index}` }));
    fixture.componentRef.setInput('entries', many);
    await fixture.whenStable();
    expect(host().querySelectorAll('.row').length).toBe(ITEM_LEDGER_ROWS);
    expect(host().querySelector('.list')?.hasAttribute('tabindex')).toBe(false);
  });

  it('shows unchanged message when nothing moved', async () => {
    fixture.componentRef.setInput('entries', [
      { ...PURCHASE, resource: 'coins', amount: 0, item: undefined },
    ]);
    await fixture.whenStable();
    expect(host().querySelector('.name')).not.toBeNull();
    expect(host().querySelector('.unchanged')).not.toBeNull();
  });

  it('renders multiple resource amounts for joined transactions', async () => {
    const joined: WalletMovement = {
      ...PURCHASE,
      resource: 'coins',
      amount: -50,
      legs: [PURCHASE],
    };
    fixture.componentRef.setInput('entries', [joined]);
    await fixture.whenStable();
    expect(host().querySelectorAll('app-resource-amount').length).toBe(2);
  });

  it('shows the loading state instead of the list', async () => {
    fixture.componentRef.setInput('loading', true);
    await fixture.whenStable();
    expect(host().querySelector('[aria-busy="true"]')).not.toBeNull();
    expect(host().querySelector('.list')).toBeNull();
  });

  it('asks to retry after a failure', async () => {
    fixture.componentRef.setInput('error', true);
    await fixture.whenStable();
    const retry = vi.fn();
    fixture.componentInstance.retry.subscribe(retry);
    host().querySelector<HTMLElement>('generic-button')?.click();
    expect(retry).toHaveBeenCalledOnce();
  });

  it('says so when there are no movements', async () => {
    fixture.componentRef.setInput('entries', []);
    await fixture.whenStable();
    expect(host().querySelector('.empty')).not.toBeNull();
  });
});
