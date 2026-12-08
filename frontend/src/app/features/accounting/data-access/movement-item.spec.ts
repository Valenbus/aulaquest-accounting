import { HttpErrorResponse, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ApplicationRef, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';

import { SKIP_ERROR_TOAST } from '../../../core/interceptors/auth.interceptor';
import { caseConverterInterceptor } from '../../../core/interceptors/case-converter.interceptor';
import {
  EMPTY_ORDER_INDEX,
  MovementItemService,
  aiCreditOrderNames,
  chestOrderRefs,
  orderReadFailed,
  toMovementItem,
} from './movement-item';

describe('toMovementItem', () => {
  it('takes the name of the order and the sprite of its item type', () => {
    expect(toMovementItem({ customName: 'Escudo', itemType: 'SHIELD' })).toEqual({
      name: 'Escudo',
      kind: 'shield',
    });
  });

  it('draws the AI token for a pack of AI credits', () => {
    expect(toMovementItem({ customName: 'Paquete 5.000', itemType: 'AI_CREDITS' })).toEqual({
      name: 'Paquete 5.000',
      kind: 'ai-token',
    });
  });

  it('leaves the name out when Mercado sends none, and draws a chest for an unknown type', () => {
    expect(toMovementItem({ customName: ' ', itemType: null })).toEqual({
      name: null,
      kind: 'chest',
    });
  });
});

describe('orderReadFailed', () => {
  it('counts a failure that may pass: the network, the server or a refused read', () => {
    for (const status of [0, 401, 403, 500, 503]) {
      expect(orderReadFailed(new HttpErrorResponse({ status }))).toBe(true);
    }
  });

  it('does not count a 404, which only means Mercado has no such order', () => {
    expect(orderReadFailed(new HttpErrorResponse({ status: 404 }))).toBe(false);
  });

  it('says nothing failed when there is no error', () => {
    expect(orderReadFailed(undefined)).toBe(false);
  });
});

describe('MovementItemService', () => {
  const setup = (): {
    service: MovementItemService;
    http: HttpTestingController;
    stable: () => Promise<void>;
  } => {
    TestBed.configureTestingModule({
      providers: [
        provideHttpClient(withInterceptors([caseConverterInterceptor])),
        provideHttpClientTesting(),
      ],
    });
    return {
      service: TestBed.inject(MovementItemService),
      http: TestBed.inject(HttpTestingController),
      stable: () => TestBed.inject(ApplicationRef).whenStable(),
    };
  };

  it('reads nothing until a purchase is opened', () => {
    const { service, http } = setup();
    TestBed.runInInjectionContext(() => service.orderResource(() => undefined));
    TestBed.tick();

    http.expectNone(() => true);
  });

  it('reads the order by its reference, without the error toast, from the snake_case wire', async () => {
    const { service, http, stable } = setup();
    const resource = TestBed.runInInjectionContext(() => service.orderResource(() => 'uuid-1'));
    TestBed.tick();

    const request = http.expectOne(r => r.url.endsWith('/market/orders/uuid-1'));
    expect(request.request.context.get(SKIP_ERROR_TOAST)).toBe(true);
    request.flush({ order_id: 7, custom_name: 'Escudo', item_type: 'SHIELD' });
    await stable();

    expect(resource.value()).toMatchObject({ customName: 'Escudo', itemType: 'SHIELD' });
  });

  it('reads again when another purchase is opened', async () => {
    const { service, http, stable } = setup();
    const ref = signal('uuid-1');
    TestBed.runInInjectionContext(() => service.orderResource(ref));
    TestBed.tick();
    http.expectOne(r => r.url.endsWith('/market/orders/uuid-1')).flush({ custom_name: 'A' });
    await stable();

    ref.set('uuid-2');
    TestBed.tick();

    http.expectOne(r => r.url.endsWith('/market/orders/uuid-2'));
  });

  it('reports a failed read so the detail can leave the item out', async () => {
    const { service, http, stable } = setup();
    const resource = TestBed.runInInjectionContext(() => service.orderResource(() => 'uuid-1'));
    TestBed.tick();

    http
      .expectOne(r => r.url.endsWith('/market/orders/uuid-1'))
      .flush(null, { status: 404, statusText: 'Not Found' });
    await stable();

    expect(resource.hasValue()).toBe(false);
    expect(resource.error()).toBeTruthy();
  });

  it('indexes the chests and the AI credits packs of the own orders, from the snake_case wire', async () => {
    const { service, http, stable } = setup();
    const resource = TestBed.runInInjectionContext(() => service.marketOrdersResource(() => 'c1'));
    TestBed.tick();

    const request = http.expectOne(r => r.url.endsWith('/market/orders'));
    expect(request.request.context.get(SKIP_ERROR_TOAST)).toBe(true);
    request.flush({
      content: [
        { order_ref: 'CH-1', offer_id: null, item_type: 'SHIELD' },
        { order_ref: 'AI-1', offer_id: 9, custom_name: 'Paquete chico', item_type: 'AI_CREDITS' },
        { order_ref: 'sh-1', offer_id: 3, custom_name: 'Escudo', item_type: 'SHIELD' },
      ],
      page: { total_pages: 1 },
    });
    await stable();

    expect([...(resource.value()?.chests ?? [])]).toEqual(['ch-1']);
    expect([...(resource.value()?.aiCredits ?? [])]).toEqual([['ai-1', 'Paquete chico']]);
  });

  it('answers an empty index when Mercado fails, so the purchases read as before', async () => {
    const { service, http, stable } = setup();
    const resource = TestBed.runInInjectionContext(() => service.marketOrdersResource(() => 'c1'));
    TestBed.tick();

    http
      .expectOne(r => r.url.endsWith('/market/orders'))
      .flush(null, { status: 503, statusText: 'Unavailable' });
    await stable();

    expect(resource.value()).toBe(EMPTY_ORDER_INDEX);
  });
});

describe('aiCreditOrderNames', () => {
  it('keeps the store orders of AI credits, with the name of their pack', () => {
    expect([
      ...aiCreditOrderNames([
        { orderRef: 'O-1', offerId: 4, customName: ' Paquete 5.000 ', itemType: 'AI_CREDITS' },
        { orderRef: 'o-2', offerId: 5, customName: ' ', itemType: 'AI_CREDITS' },
        { orderRef: 'o-3', offerId: 6, customName: 'Escudo', itemType: 'SHIELD' },
        // A chest that gave credits stays a chest.
        { orderRef: 'o-4', offerId: null, customName: null, itemType: 'AI_CREDITS' },
      ]),
    ]).toEqual([
      ['o-1', 'Paquete 5.000'],
      ['o-2', null],
    ]);
  });
});

describe('chestOrderRefs', () => {
  it('reads an own order without an offer as a chest', () => {
    expect([
      ...chestOrderRefs([
        { orderRef: 'O-1', offerId: null },
        { orderRef: 'o-2', offerId: 7 },
        { orderRef: 'o-3' },
      ]),
    ]).toEqual(['o-1', 'o-3']);
  });
});
