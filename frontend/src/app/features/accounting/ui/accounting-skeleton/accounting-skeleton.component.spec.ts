import { ComponentFixture, TestBed } from '@angular/core/testing';

import {
  AccountingSkeletonComponent,
  type AccountingSkeletonView,
} from './accounting-skeleton.component';

describe('AccountingSkeletonComponent', () => {
  let fixture: ComponentFixture<AccountingSkeletonComponent>;
  let host: HTMLElement;

  const show = (view: AccountingSkeletonView): void => {
    fixture.componentRef.setInput('view', view);
    fixture.detectChanges();
  };

  beforeEach(() => {
    fixture = TestBed.createComponent(AccountingSkeletonComponent);
    fixture.componentRef.setInput('label', 'Cargando tu economía...');
    host = fixture.nativeElement as HTMLElement;
  });

  it('announces the loading once, from a status with only its text', () => {
    show('wallet');

    const status = host.querySelectorAll('[role="status"]');
    expect(status.length).toBe(1);
    expect(status[0].textContent?.trim()).toBe('Cargando tu economía...');
    expect(status[0].hasAttribute('aria-busy')).toBe(false);
    expect(status[0].hasAttribute('aria-label')).toBe(false);
    expect(host.querySelector('[aria-label]')).toBeNull();
  });

  it('draws the cards of the wallet: the coins, the three resources and the three lists', () => {
    show('wallet');

    expect(host.querySelector('.hero')).not.toBeNull();
    expect(host.querySelectorAll('.stats generic-card').length).toBe(3);
    expect(host.querySelectorAll('.cards generic-card').length).toBe(3);
  });

  it('draws the available items beside the backpack and its slots', () => {
    show('inventory');

    expect(host.querySelectorAll('.inventory > generic-card').length).toBe(2);
    expect(host.querySelectorAll('.slots generic-skeleton').length).toBe(15);
    expect(host.querySelector('.wallet')).toBeNull();
  });

  it('draws the rows of the full list of movements', () => {
    show('movements');

    expect(host.querySelectorAll('.row').length).toBe(6);
  });
});
