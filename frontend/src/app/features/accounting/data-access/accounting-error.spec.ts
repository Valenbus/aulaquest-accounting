import { HttpErrorResponse, HttpHeaders } from '@angular/common/http';

import { ApiError, ProblemDetails } from '../../../core/models/problem-details.model';
import type { AccountingLoadErrorKind } from './accounting-error';
import {
  equipmentRejectionKey,
  equipmentSaveErrorKey,
  generalErrorMessageKey,
  toAccountingLoadError,
} from './accounting-error';

const httpError = (
  status: number,
  body: unknown = null,
  headers?: HttpHeaders,
): HttpErrorResponse => new HttpErrorResponse({ status, error: body, headers });

/** An Accounting `ErrorApi` after `caseConverterInterceptor`, with the common contract `code`. */
const errorApi = (
  status: number,
  code: string,
  extra: Record<string, unknown> = {},
): HttpErrorResponse =>
  httpError(status, { error: 'LEGACY', code, params: {}, errors: [], ...extra });

describe('toAccountingLoadError', () => {
  const BY_CODE: [number, string, AccountingLoadErrorKind][] = [
    [401, 'UNAUTHENTICATED', 'session-expired'],
    [403, 'FORBIDDEN', 'forbidden'],
    [404, 'ACCOUNTING_ACCOUNT_NOT_FOUND', 'no-account'],
    [404, 'ACCOUNTING_ACCOUNT_PROVISIONING', 'provisioning'],
    [409, 'ACCOUNTING_ACCOUNT_INACTIVE', 'inactive'],
    [503, 'ACCOUNTING_ACCOUNT_BUSY', 'busy'],
    [503, 'SERVICE_UNAVAILABLE', 'unavailable'],
    [502, 'BAD_GATEWAY', 'unavailable'],
    [503, 'ACCOUNTING_LIFE_PARAMETERS_UNAVAILABLE', 'unavailable'],
    [400, 'VALIDATION_ERROR', 'client-error'],
    [400, 'BAD_REQUEST', 'client-error'],
    [404, 'ROUTE_NOT_FOUND', 'client-error'],
    [405, 'METHOD_NOT_ALLOWED', 'client-error'],
    [415, 'UNSUPPORTED_MEDIA_TYPE', 'client-error'],
    [500, 'INTERNAL_ERROR', 'unknown'],
    [500, 'SOMETHING_NEW', 'unknown'],
  ];

  it('reads each code of the catalog as its group', () => {
    for (const [status, code, kind] of BY_CODE) {
      expect(toAccountingLoadError(errorApi(status, code))).toEqual({ kind, status, code });
    }
  });

  it('groups by code, not by the legacy error', () => {
    expect(
      toAccountingLoadError(
        httpError(404, { error: 'ACCOUNT_NOT_FOUND', code: 'ACCOUNTING_ACCOUNT_PROVISIONING' }),
      ).kind,
    ).toBe('provisioning');
  });

  const BY_LEGACY_ERROR: [string, number, AccountingLoadErrorKind, string][] = [
    ['ACCOUNT_NOT_FOUND', 404, 'no-account', 'ACCOUNTING_ACCOUNT_NOT_FOUND'],
    ['ACCOUNT_NOT_YET_PROVISIONED', 404, 'provisioning', 'ACCOUNTING_ACCOUNT_PROVISIONING'],
    // GET .../accounts/me after an unenrollment (tpi-accounting#228): 409 while Courses still
    // authorizes the student, 403 once it processed the unenrollment.
    ['ACCOUNT_INACTIVE', 409, 'inactive', 'ACCOUNTING_ACCOUNT_INACTIVE'],
    ['ACCESS_FORBIDDEN', 403, 'forbidden', 'FORBIDDEN'],
    ['DEPENDENCY_UNAVAILABLE', 503, 'unavailable', 'SERVICE_UNAVAILABLE'],
    ['RESOURCE_BUSY', 503, 'busy', 'ACCOUNTING_ACCOUNT_BUSY'],
    ['DEPENDENCY_ERROR', 502, 'unavailable', 'BAD_GATEWAY'],
    ['POLICY_UNAVAILABLE', 503, 'unavailable', 'SERVICE_UNAVAILABLE'],
    ['RESOURCE_NOT_FOUND', 404, 'client-error', 'ROUTE_NOT_FOUND'],
    ['INVALID_REQUEST_BODY', 400, 'client-error', 'BAD_REQUEST'],
  ];

  it('falls back to the legacy error when there is no code', () => {
    for (const [error, status, kind, code] of BY_LEGACY_ERROR) {
      expect(toAccountingLoadError(httpError(status, { error }))).toEqual({ kind, status, code });
    }
  });

  it('keeps the request id of the body, or of the header when the body has none', () => {
    expect(
      toAccountingLoadError(errorApi(404, 'ACCOUNTING_ACCOUNT_NOT_FOUND', { requestId: 'req-1' }))
        .requestId,
    ).toBe('req-1');
    const headers = new HttpHeaders({ 'X-Request-Id': 'req-header' });
    expect(toAccountingLoadError(httpError(503, null, headers)).requestId).toBe('req-header');
  });

  it('reads how long a busy account asks to wait, from params or from Retry-After', () => {
    expect(
      toAccountingLoadError(
        errorApi(503, 'ACCOUNTING_ACCOUNT_BUSY', { params: { retryAfterSeconds: 2 } }),
      ).retryAfterSeconds,
    ).toBe(2);
    const headers = new HttpHeaders({ 'Retry-After': '5' });
    expect(
      toAccountingLoadError(
        httpError(503, { code: 'ACCOUNTING_ACCOUNT_BUSY', params: {} }, headers),
      ).retryAfterSeconds,
    ).toBe(5);
  });

  it('reads a bare 404 as an unavailable route, and nobody answering as unavailable', () => {
    for (const status of [404, 503, 502, 504, 0]) {
      expect(toAccountingLoadError(httpError(status)).kind).toBe('unavailable');
    }
  });

  it('reads a bare 401 as an expired session and a bare 403 as forbidden', () => {
    expect(toAccountingLoadError(httpError(401)).kind).toBe('session-expired');
    expect(toAccountingLoadError(httpError(403)).kind).toBe('forbidden');
  });

  it('never carries the backend message', () => {
    const result = toAccountingLoadError(
      errorApi(500, 'INTERNAL_ERROR', { message: 'stack trace here' }),
    );

    expect(JSON.stringify(result)).not.toContain('stack trace');
  });

  it('reads a non HTTP error as unknown', () => {
    expect(toAccountingLoadError(new Error('boom'))).toEqual({ kind: 'unknown' });
  });

  describe('as an ApiError built by authInterceptor', () => {
    const problemError = (
      status: number,
      slug: string,
      extra: Record<string, unknown> = {},
    ): ApiError => {
      const problem = {
        type: `https://errors.tpi/${slug}`,
        title: slug,
        status,
        detail: 'internal detail',
        instance: '/api/accounting/courses/c-1/accounts/me',
        requestId: 'gw-1',
        ...extra,
      } as ProblemDetails;
      return new ApiError(problem, slug as ApiError['slug']);
    };

    it('reads a route the Gateway does not expose as unavailable, keeping its request id', () => {
      expect(toAccountingLoadError(problemError(404, 'route-not-found'))).toEqual({
        kind: 'unavailable',
        status: 404,
        code: 'route-not-found',
        requestId: 'gw-1',
      });
    });

    it('reads a Gateway 503 as unavailable, a 403 as forbidden and a 401 as session expired', () => {
      expect(toAccountingLoadError(problemError(503, 'service-unavailable')).kind).toBe(
        'unavailable',
      );
      expect(toAccountingLoadError(problemError(403, 'access-denied')).kind).toBe('forbidden');
      expect(toAccountingLoadError(problemError(401, 'not-authenticated')).kind).toBe(
        'session-expired',
      );
    });

    it('reads a Gateway method-not-allowed as a front error', () => {
      expect(toAccountingLoadError(problemError(405, 'method-not-allowed')).kind).toBe(
        'client-error',
      );
    });

    it('reads the Accounting code once the interceptor recognises the common contract', () => {
      const accounting = problemError(404, 'about:blank', {
        type: 'about:blank',
        code: 'ACCOUNTING_ACCOUNT_PROVISIONING',
        params: {},
      });

      expect(toAccountingLoadError(accounting)).toEqual({
        kind: 'provisioning',
        status: 404,
        code: 'ACCOUNTING_ACCOUNT_PROVISIONING',
        requestId: 'gw-1',
      });
    });

    it('reads the wait of a busy account from the problem params', () => {
      const busy = problemError(503, 'about:blank', {
        code: 'ACCOUNTING_ACCOUNT_BUSY',
        params: { retryAfterSeconds: 3 },
      });

      const result = toAccountingLoadError(busy);

      expect(result.kind).toBe('busy');
      expect(result.retryAfterSeconds).toBe(3);
    });

    it('never carries the problem detail', () => {
      expect(JSON.stringify(toAccountingLoadError(problemError(500, 'internal')))).not.toContain(
        'internal detail',
      );
    });
  });
});

describe('equipmentRejectionKey', () => {
  it('uses the message of the code when every rejected item shares it', () => {
    expect(
      equipmentRejectionKey([
        { code: 'ACCOUNTING_ITEM_NOT_OWNED' },
        { code: 'ACCOUNTING_ITEM_NOT_OWNED' },
      ]),
    ).toBe('accounting.inventory.rejected.ACCOUNTING_ITEM_NOT_OWNED');
  });

  it('falls back to the legacy reason when there is no code', () => {
    expect(equipmentRejectionKey([{ reason: 'PURCHASE_NOT_CONFIRMED' }])).toBe(
      'accounting.inventory.rejected.ACCOUNTING_ITEM_PURCHASE_NOT_CONFIRMED',
    );
    expect(equipmentRejectionKey([{ reason: 'ITEM_NOT_AVAILABLE' }])).toBe(
      'accounting.inventory.rejected.ACCOUNTING_ITEM_NOT_AVAILABLE',
    );
    expect(equipmentRejectionKey([{ reason: 'ITEM_NOT_OWNED_BY_STUDENT' }])).toBe(
      'accounting.inventory.rejected.ACCOUNTING_ITEM_NOT_OWNED',
    );
  });

  it('has its own message for an item put in a row that does not take it', () => {
    expect(equipmentRejectionKey([{ code: 'ACCOUNTING_ITEM_ROW_NOT_ALLOWED' }])).toBe(
      'accounting.inventory.rejected.ACCOUNTING_ITEM_ROW_NOT_ALLOWED',
    );
    expect(equipmentRejectionKey([{ reason: 'ROW_NOT_ALLOWED' }])).toBe(
      'accounting.inventory.rejected.ACCOUNTING_ITEM_ROW_NOT_ALLOWED',
    );
    expect(equipmentRejectionKey([{ reason: 'DUPLICATE_EFFECT_IN_ROW' }])).toBe(
      'accounting.inventory.rejected.ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW',
    );
  });

  it('uses the general message for mixed, unknown or missing codes', () => {
    expect(
      equipmentRejectionKey([
        { code: 'ACCOUNTING_ITEM_NOT_OWNED' },
        { code: 'ACCOUNTING_ITEM_NOT_AVAILABLE' },
      ]),
    ).toBe('accounting.inventory.saveRejected');
    expect(equipmentRejectionKey([{ code: 'SOMETHING_NEW' }])).toBe(
      'accounting.inventory.saveRejected',
    );
    expect(equipmentRejectionKey([{}])).toBe('accounting.inventory.saveRejected');
  });
});

describe('equipmentSaveErrorKey', () => {
  it('says why a save failed when the account is busy or closed', () => {
    expect(equipmentSaveErrorKey(errorApi(503, 'ACCOUNTING_ACCOUNT_BUSY'))).toBe(
      'accounting.inventory.saveBusy',
    );
    expect(equipmentSaveErrorKey(errorApi(409, 'ACCOUNTING_ACCOUNT_INACTIVE'))).toBe(
      'accounting.inventory.saveInactive',
    );
  });

  it('uses the general message for anything else, an internal error included', () => {
    expect(equipmentSaveErrorKey(errorApi(500, 'INTERNAL_ERROR'))).toBe(
      'accounting.inventory.saveFailed',
    );
    expect(equipmentSaveErrorKey(httpError(0))).toBe('accounting.inventory.saveFailed');
  });
});

describe('generalErrorMessageKey', () => {
  it('reuses the interceptor message for the failures common to every service', () => {
    expect(generalErrorMessageKey('session-expired')).toBe('errors.byType.not-authenticated');
    expect(generalErrorMessageKey('forbidden')).toBe('errors.byType.access-denied');
    expect(generalErrorMessageKey('unavailable')).toBe('errors.byType.service-unavailable');
  });

  it('leaves the failures only Accounting knows to its own copy', () => {
    const own: AccountingLoadErrorKind[] = [
      'no-account',
      'provisioning',
      'inactive',
      'busy',
      'client-error',
      'unknown',
    ];

    expect(own.map(generalErrorMessageKey)).toEqual(own.map(() => undefined));
  });
});
