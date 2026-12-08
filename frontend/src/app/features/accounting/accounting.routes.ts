import { inject } from '@angular/core';
import {
  CanActivateFn,
  ResolveFn,
  Router,
  Routes,
  UrlMatchResult,
  UrlSegment,
} from '@angular/router';

import {
  organizationPathPrefix,
  scopeOrganizationPath,
} from '../../core/organization/organization-route.util';
import { I18nPort } from '../../core/i18n';

/** Sections of Economía with a path of their own; the wallet is the empty path. */
const SECTION_PATHS = new Set(['movements', 'inventory']);

/**
 * Matches the wallet (`''`) and its `movements` and `inventory` sections with a single route, and
 * hands the section over as the `view` parameter. One route means one page instance: the router
 * keeps it when the student switches tabs, so its resources keep what they already loaded instead
 * of asking for it again.
 * @param segments the URL segments left under `/accounting`
 * @returns the match, or `null` for any other path
 */
export function accountingViewMatcher(segments: UrlSegment[]): UrlMatchResult | null {
  if (segments.length === 0) {
    return { consumed: [] };
  }
  const [section] = segments;
  return segments.length === 1 && SECTION_PATHS.has(section.path)
    ? { consumed: segments, posParams: { view: section } }
    : null;
}

/**
 * The old course inventory (`/courses/:cohortId/inventory`): the wallet at the root, then
 * `equipment` and `movements`. Billetera is a global page now, so these paths only redirect there.
 */
export function courseInventoryMatcher(segments: UrlSegment[]): UrlMatchResult | null {
  if (segments.length === 0) {
    return { consumed: [] };
  }
  const [section] = segments;
  if (segments.length !== 1 || !['equipment', 'movements'].includes(section.path)) return null;
  const view = section.path === 'equipment' ? new UrlSegment('inventory', {}) : section;
  return { consumed: segments, posParams: { view } };
}

/**
 * Sends the old course inventory to the same view of the global page, naming its course in
 * `?course=` and keeping the rest of the link.
 */
const toGlobalInventory: CanActivateFn = (route, state) => {
  const course: unknown = route.pathFromRoot.find(r => r.params['cohortId'])?.params['cohortId'];
  const view = route.paramMap.get('view');
  const base = scopeOrganizationPath(organizationPathPrefix(state.url), '/accounting');
  return inject(Router).createUrlTree([base, ...(view ? [view] : [])], {
    queryParams: {
      ...route.queryParams,
      ...(typeof course === 'string' && course ? { course } : {}),
    },
    fragment: route.fragment ?? undefined,
  });
};

export const COURSE_INVENTORY_ROUTES: Routes = [
  { matcher: courseInventoryMatcher, canActivate: [toGlobalInventory], children: [] },
];

const accountingTitle: ResolveFn<string> = route => {
  const i18n = inject(I18nPort);
  switch (route.paramMap.get('view')) {
    case 'movements':
      return i18n.t('accounting.page.movements');
    case 'inventory':
      return i18n.t('accounting.page.inventory');
    default:
      return i18n.t('accounting.page.wallet');
  }
};

/**
 * `/accounting` is the wallet of Economía, `/accounting/movements` the full list of its movements
 * (`?scope=auctions` for the auctions only) and `/accounting/inventory` its inventory.
 */
export const ACCOUNTING_ROUTES: Routes = [
  {
    matcher: accountingViewMatcher,
    title: accountingTitle,
    data: { breadcrumbHidden: true },
    loadComponent: () =>
      import('./pages/accounting-page/accounting-page.component').then(
        m => m.AccountingPageComponent,
      ),
  },
];
