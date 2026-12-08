import { HttpContext, HttpResourceRef } from '@angular/common/http';
import { Injectable, ResourceRef, inject } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';

import { catchError, map, of } from 'rxjs';

import type { ItemKind } from '@2026-p4-fe/ui';

import { errorStatus, skipErrorToast } from '../../../core/http';
import { HttpGenericService } from '../../../core/http/http-generic.service';
import { SKIP_ERROR_TOAST } from '../../../core/interceptors/auth.interceptor';

import { itemArt } from './item-art';
import { readAllPages } from './read-all-pages';

/** One own order of the list (`GET /market/orders`), with the fields read here. */
export interface BackendOrderSummary {
  orderRef?: string | null;
  /** Null or missing for a chest: only an order of the store names its offer. */
  offerId?: number | null;
  /** Name the offer was published with. */
  customName?: string | null;
  /** Catalog type of what was bought, e.g. `AI_CREDITS`; null on old orders. */
  itemType?: string | null;
}

/**
 * What the own orders of a course tell the movements, by reference in lower case: which are
 * chests (paid as a purchase) and which bought AI credits, with the name of their offer (null when
 * Mercado has none). Accounting keeps neither: only Mercado knows what an order bought.
 */
export interface MarketOrderIndex {
  chests: ReadonlySet<string>;
  aiCredits: ReadonlyMap<string, string | null>;
}

/** An index that tells nothing: every purchase reads as a plain one. */
export const EMPTY_ORDER_INDEX: MarketOrderIndex = { chests: new Set(), aiCredits: new Map() };

/**
 * The AI credits packs bought in the store, with the name of their offer. The credits are LLM's:
 * the movement is only the coins they cost, named after the pack. A chest that gave credits stays
 * a chest, so only an order with an offer counts.
 */
export function aiCreditOrderNames(
  orders: readonly BackendOrderSummary[],
): Map<string, string | null> {
  const packs = new Map<string, string | null>();
  for (const order of orders) {
    if (!order.orderRef || (order.offerId ?? null) === null || order.itemType !== 'AI_CREDITS') {
      continue;
    }
    const name = order.customName?.trim() ?? '';
    packs.set(order.orderRef.toLowerCase(), name === '' ? null : name);
  }
  return packs;
}

interface BackendOrdersPage {
  content: BackendOrderSummary[];
  page?: { totalPages?: number };
}

/** Largest page of the own orders. */
const ORDERS_PAGE_SIZE = 100;

/**
 * The chest orders of a list of own orders, by reference in lower case. Mercado lists a chest
 * order without an offer: the summary carries no kind of its own.
 */
export function chestOrderRefs(orders: readonly BackendOrderSummary[]): Set<string> {
  return new Set(
    orders.flatMap(order =>
      order.orderRef && (order.offerId ?? null) === null ? [order.orderRef.toLowerCase()] : [],
    ),
  );
}

/** One own Mercado order (`GET /market/orders/{orderRef}`), with the fields read here. */
export interface BackendMarketOrder {
  /** Name the offer was published with; missing when the offer no longer exists. */
  customName?: string | null;
  /** Catalog type of the item bought, e.g. `SHIELD`; old orders may omit it. */
  itemType?: string | null;
}

/** Item a purchase movement bought, as its detail shows it. */
export interface MovementItem {
  /** Name of the item, or null when Mercado does not send it. */
  name: string | null;
  /** Sprite of the item. */
  kind: ItemKind;
}

/**
 * Item a Mercado order bought.
 * @param order order as Mercado sends it
 * @returns its name (null when blank) and its sprite
 */
export function toMovementItem(order: BackendMarketOrder): MovementItem {
  const name = order.customName?.trim() ?? '';
  return { name: name === '' ? null : name, kind: itemArt(order.itemType ?? undefined).kind };
}

/**
 * Whether the read of an order failed for a reason that may pass (the network, the server, a
 * refused read). A 404 only means Mercado has no such order, which the detail already leaves out.
 * @param error what the read of the order failed with, if it did
 * @returns true when the detail should say the item could not be read
 */
export function orderReadFailed(error: unknown): boolean {
  return !!error && errorStatus(error) !== 404;
}

/**
 * Reads the Mercado order of a purchase, so its detail can name the item it bought. The call
 * carries `SKIP_ERROR_TOAST`: the detail row reports a failed read itself (see {@link orderReadFailed}).
 * Only a 404 is an absence the student has nothing to act on: the offer no longer exists, so the
 * detail leaves the item out.
 */
@Injectable({ providedIn: 'root' })
export class MovementItemService {
  private readonly http = inject(HttpGenericService);

  /**
   * The own chest and AI credits orders of a course, so neither reads as a plain purchase:
   * Accounting pays both as one. A failure answers none, and they read as purchases, as before.
   * @param courseId course of the orders; undefined skips the call
   */
  marketOrdersResource(
    courseId: () => string | undefined,
  ): ResourceRef<MarketOrderIndex | undefined> {
    return rxResource({
      params: courseId,
      stream: ({ params: id }) =>
        readAllPages(
          page =>
            this.http.get<BackendOrdersPage>('/market/orders', {
              params: { courseId: id, page, size: ORDERS_PAGE_SIZE },
              context: skipErrorToast(),
            }),
          order => order.orderRef ?? '',
          first => first.page?.totalPages,
          (first, content) => ({ ...first, content }),
        ).pipe(
          map((page): MarketOrderIndex => ({
            chests: chestOrderRefs(page.content),
            aiCredits: aiCreditOrderNames(page.content),
          })),
          catchError(() => of(EMPTY_ORDER_INDEX)),
        ),
    });
  }

  /**
   * Signal-based query of one own order; must be called in an injection context.
   * @param orderRef reference the ledger keeps for the purchase, the `orderRef` of its order;
   * undefined skips the call
   * @returns the order resource
   */
  orderResource(
    orderRef: () => string | undefined,
  ): HttpResourceRef<BackendMarketOrder | undefined> {
    return this.http.resource<BackendMarketOrder>(() => {
      const ref = orderRef();
      return ref
        ? {
            url: `/market/orders/${encodeURIComponent(ref)}`,
            context: new HttpContext().set(SKIP_ERROR_TOAST, true),
          }
        : undefined;
    });
  }
}
