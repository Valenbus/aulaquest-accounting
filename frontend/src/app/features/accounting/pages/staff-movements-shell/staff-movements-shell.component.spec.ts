import { Component, Signal, signal } from '@angular/core';
import { Router, provideRouter, withComponentInputBinding } from '@angular/router';
import { RouterTestingHarness } from '@angular/router/testing';
import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';

import { provideSpanishI18n } from '../../../../core/i18n/i18n-testing';
import { CourseMarketContextService } from '../../../marketplace/data-access/course-market-context.service';
import { StaffMovementsShellComponent } from './staff-movements-shell.component';

@Component({ selector: 'app-screen-stub', template: '' })
class ScreenStubComponent {}

describe('StaffMovementsShellComponent', () => {
  async function open(url: string): Promise<{ host: HTMLElement; router: Router }> {
    TestBed.configureTestingModule({
      providers: [
        provideSpanishI18n(),
        {
          provide: CourseMarketContextService,
          useValue: { courseName: (): Signal<string> => signal('Programación II') },
        },
        provideRouter(
          [
            {
              path: 'courses/:courseId/market/movements',
              component: StaffMovementsShellComponent,
              children: [
                { path: '', pathMatch: 'full', component: ScreenStubComponent },
                { path: '**', redirectTo: '' },
              ],
            },
          ],
          withComponentInputBinding(),
        ),
      ],
    });
    const harness = await RouterTestingHarness.create(url);
    return { host: harness.routeNativeElement!, router: TestBed.inject(Router) };
  }

  it('shows the economy of the course under the market tabs, with Movimientos as the current one', async () => {
    const { host } = await open('/courses/c1/market/movements');

    expect(host.querySelector('app-screen-stub')).not.toBeNull();
    const current = host.querySelector('app-manage-market-header a[aria-current="page"]');
    expect(current?.textContent?.trim()).toBe('Movimientos');
    expect(current?.getAttribute('href')).toBe('/courses/c1/market/movements');
    // The course layout draws the switcher of the market: the section adds none of its own.
    expect(host.querySelector('app-course-switcher')).toBeNull();
  });

  it('takes an old link to the ranking of the section back to the economy', async () => {
    const { router } = await open('/courses/c1/market/movements/ranking/c1');
    expect(router.url).toBe('/courses/c1/market/movements');
  });
});
