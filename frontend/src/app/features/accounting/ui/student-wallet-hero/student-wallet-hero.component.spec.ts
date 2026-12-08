import { ComponentFixture, TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';

import { StudentWalletHeroComponent } from './student-wallet-hero.component';
import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';

describe('StudentWalletHeroComponent', () => {
  let fixture: ComponentFixture<StudentWalletHeroComponent>;
  let host: HTMLElement;

  const show = (coins: number, reservedCoins?: number): void => {
    fixture.componentRef.setInput('courseName', 'Prueba profe');
    fixture.componentRef.setInput('movementsLink', '/courses/c1/inventory/movements');
    fixture.componentRef.setInput('movementsParams', { resource: 'coins' });
    fixture.componentRef.setInput('coins', coins);
    if (reservedCoins !== undefined) fixture.componentRef.setInput('reservedCoins', reservedCoins);
    fixture.detectChanges();
  };
  const text = (): string => (host.textContent ?? '').replace(/\s+/g, ' ');

  beforeEach(async () => {
    await TestBed.configureTestingModule({
      providers: [provideSpanishI18n(), provideRouter([])],
      imports: [StudentWalletHeroComponent],
    }).compileComponents();
    fixture = TestBed.createComponent(StudentWalletHeroComponent);
    host = fixture.nativeElement as HTMLElement;
  });

  it('shows the course, the available coins and where they can be used', () => {
    show(1200);

    expect(text()).toContain('Prueba profe');
    expect(text()).toContain('Monedas disponibles');
    expect(text()).toContain('1.200');
    expect(text()).toContain('Disponibles para usar únicamente en Prueba profe.');
  });

  it('always shows both available and reserved coin sections, even when reserved coins are zero', () => {
    show(200, 50);
    expect(text()).toContain('Monedas disponibles');
    expect(text()).toContain('Monedas reservadas');
    expect(host.querySelector('.reserved-num')?.textContent).toContain('50');

    fixture.componentRef.setInput('reservedCoins', 0);
    fixture.detectChanges();

    expect(text()).toContain('Monedas reservadas');
    expect(host.querySelector('.reserved-num')?.textContent).toContain('0');
    expect(host.querySelector('.reserved')).not.toBeNull();
  });

  it('keeps the help of both available and reserved coins', () => {
    show(200, 0);
    expect(host.querySelectorAll('app-help-hint').length).toBe(2);

    fixture.componentRef.setInput('reservedCoins', 50);
    fixture.detectChanges();

    expect(host.querySelectorAll('app-help-hint').length).toBe(2);
  });

  it('links to the movements of coins, filtered by coins', () => {
    show(200);

    const link = host.querySelector<HTMLAnchorElement>('a.see');

    expect(link?.textContent).toContain('Ver movimientos de monedas');
    expect(link?.getAttribute('href')).toBe('/courses/c1/inventory/movements?resource=coins');
  });

  it('does not render an auctions button in the reserved section', () => {
    show(200, 50);

    const links = Array.from(host.querySelectorAll('a'));
    const auctionsLink = links.find(link => link.textContent?.includes('Ver mis subastas'));

    expect(auctionsLink).toBeUndefined();
  });

  it('names the section for assistive technology', () => {
    show(200);

    expect(host.querySelector('section')?.getAttribute('aria-label')).toBe(
      'Tus monedas en el curso',
    );
  });

  it('caps huge balances at "999.999+", with the whole figure for screen readers and on hover', () => {
    show(1_000_000, 2_500_000);

    const coins = host.querySelector('.available app-shown-figure');
    expect(coins?.querySelector('[aria-hidden="true"]')?.textContent).toBe('999.999+');
    expect(coins?.querySelector('.tpi-sr-only')?.textContent).toBe('1.000.000');
    expect(coins?.getAttribute('title')).toBe('1.000.000');
    const reserved = host.querySelector('.reserved-num app-shown-figure');
    expect(reserved?.querySelector('[aria-hidden="true"]')?.textContent).toBe('999.999+');
    expect(reserved?.querySelector('.tpi-sr-only')?.textContent).toBe('2.500.000');
    expect(reserved?.getAttribute('title')).toBe('2.500.000');
  });

  it('caps a negative balance too, so it does not run out of the card', () => {
    show(-12_000_000);

    const coins = host.querySelector('.available app-shown-figure');
    expect(coins?.querySelector('[aria-hidden="true"]')?.textContent).toBe('-999.999+');
    expect(coins?.querySelector('.tpi-sr-only')?.textContent).toBe('-12.000.000');
  });

  it('writes the coins whole, with no title, under the cap', () => {
    show(999_999);

    const coins = host.querySelector('.available app-shown-figure');
    expect(coins?.textContent?.trim()).toBe('999.999');
    expect(coins?.hasAttribute('title')).toBe(false);
  });
});
