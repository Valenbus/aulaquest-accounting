import { HttpErrorResponse } from '@angular/common/http';

import {
  ApiError,
  errorMessageKey,
  type ErrorTypeSlug,
} from '../../../core/models/problem-details.model';

/**
 * How the economy page explains a failed call (agreed with Accounting for HU114, grouped by the
 * `code` of the common error contract, `docs/api_doc/error-catalog.md` of tpi-accounting):
 * - `session-expired`: there is no valid session; the student has to sign in again;
 * - `forbidden`: the signed-in role cannot read it, or Courses no longer counts the student as
 *   a participant. The latter is how most unenrollments answer (tpi-accounting#228), so an
 *   unenrollment does not always read as `inactive`;
 * - `no-account`: the student is not enrolled in that course, so Accounting has no account;
 * - `provisioning`: the student is enrolled but the account is still being created;
 * - `inactive`: Accounting already closed the account (unenrolled) while Courses still
 *   authorizes the student, the window before Courses processes the unenrollment (#228);
 * - `busy`: another operation held the account; nothing was written;
 * - `unavailable`: the service, a service behind it or the gateway did not answer, or the
 *   gateway does not expose the route;
 * - `client-error`: the front sent a request Accounting cannot take (a bug of ours);
 * - `unknown`: an internal error or anything else.
 */
export type AccountingLoadErrorKind =
  | 'session-expired'
  | 'forbidden'
  | 'no-account'
  | 'provisioning'
  | 'inactive'
  | 'busy'
  | 'unavailable'
  | 'client-error'
  | 'unknown';

/** A failed call, reduced to what the page may show. Never the backend message. */
export interface AccountingLoadError {
  kind: AccountingLoadErrorKind;
  /** HTTP status; `0` when the request never got an answer. */
  status?: number;
  /**
   * Stable code: the Accounting `code` (e.g. `ACCOUNTING_ACCOUNT_NOT_FOUND`), or the Gateway
   * problem type slug (e.g. `route-not-found`) when the failure did not come from Accounting.
   */
  code?: string;
  /** Id of the request in the Accounting logs, to report the case. */
  requestId?: string;
  /** Seconds to wait before retrying, when the answer says so (`busy`, `unavailable`). */
  retryAfterSeconds?: number;
}

/** Kind of each Accounting `code`. A code that is not here reads as `unknown`. */
const KIND_BY_CODE: Readonly<Record<string, AccountingLoadErrorKind>> = {
  UNAUTHENTICATED: 'session-expired',
  FORBIDDEN: 'forbidden',
  ACCOUNTING_ACCOUNT_NOT_FOUND: 'no-account',
  ACCOUNTING_ACCOUNT_PROVISIONING: 'provisioning',
  ACCOUNTING_ACCOUNT_INACTIVE: 'inactive',
  ACCOUNTING_ACCOUNT_BUSY: 'busy',
  SERVICE_UNAVAILABLE: 'unavailable',
  BAD_GATEWAY: 'unavailable',
  ACCOUNTING_LIFE_PARAMETERS_UNAVAILABLE: 'unavailable',
  VALIDATION_ERROR: 'client-error',
  BAD_REQUEST: 'client-error',
  ROUTE_NOT_FOUND: 'client-error',
  METHOD_NOT_ALLOWED: 'client-error',
  UNSUPPORTED_MEDIA_TYPE: 'client-error',
  INTERNAL_ERROR: 'unknown',
};

/**
 * `code` of each legacy `error`, for an answer without `code` (an Accounting version older than
 * the common contract). Same table as the catalog; goes away once `error` stops traveling.
 */
const CODE_BY_LEGACY_ERROR: Readonly<Record<string, string>> = {
  UNAUTHENTICATED: 'UNAUTHENTICATED',
  ACCESS_FORBIDDEN: 'FORBIDDEN',
  ACCOUNT_NOT_FOUND: 'ACCOUNTING_ACCOUNT_NOT_FOUND',
  ACCOUNT_NOT_YET_PROVISIONED: 'ACCOUNTING_ACCOUNT_PROVISIONING',
  ACCOUNT_INACTIVE: 'ACCOUNTING_ACCOUNT_INACTIVE',
  RESOURCE_NOT_FOUND: 'ROUTE_NOT_FOUND',
  METHOD_NOT_ALLOWED: 'METHOD_NOT_ALLOWED',
  UNSUPPORTED_MEDIA_TYPE: 'UNSUPPORTED_MEDIA_TYPE',
  INVALID_PARAMETER: 'VALIDATION_ERROR',
  INVALID_QUERY: 'VALIDATION_ERROR',
  INVALID_REQUEST_BODY: 'BAD_REQUEST',
  VALIDATION_ERROR: 'VALIDATION_ERROR',
  RESOURCE_BUSY: 'ACCOUNTING_ACCOUNT_BUSY',
  DEPENDENCY_UNAVAILABLE: 'SERVICE_UNAVAILABLE',
  DEPENDENCY_ERROR: 'BAD_GATEWAY',
  POLICY_UNAVAILABLE: 'SERVICE_UNAVAILABLE',
  LIFE_PARAMETERS_UNAVAILABLE: 'ACCOUNTING_LIFE_PARAMETERS_UNAVAILABLE',
  INTERNAL_ERROR: 'INTERNAL_ERROR',
};

/** Statuses that mean nobody answered behind the gateway. */
const UNAVAILABLE_STATUSES: ReadonlySet<number> = new Set([0, 502, 503, 504]);

const asText = (value: unknown): string | undefined =>
  typeof value === 'string' && value.trim() !== '' ? value : undefined;

const asSeconds = (value: unknown): number | undefined => {
  const seconds = typeof value === 'string' ? Number(value) : value;
  return typeof seconds === 'number' && Number.isFinite(seconds) && seconds > 0
    ? Math.ceil(seconds)
    : undefined;
};

const asRecord = (value: unknown): Record<string, unknown> =>
  typeof value === 'object' && value !== null ? (value as Record<string, unknown>) : {};

/** What every failure carries, whoever produced it. */
interface FailureFacts {
  status: number;
  /** Accounting `code`, or the one of its legacy `error`. */
  code?: string;
  /** Gateway problem type slug, when there is no Accounting `code`. */
  slug?: string;
  requestId?: string;
  retryAfterSeconds?: number;
}

/** The Accounting `code` of a body: `code` itself, or the one its legacy `error` stands for. */
function contractCode(body: Record<string, unknown>): string | undefined {
  const legacy = asText(body['error']);
  return asText(body['code']) ?? (legacy ? CODE_BY_LEGACY_ERROR[legacy] : undefined);
}

const compact = (facts: FailureFacts): FailureFacts =>
  Object.fromEntries(
    Object.entries(facts).filter(([, value]) => value !== undefined),
  ) as unknown as FailureFacts;

/**
 * Facts of a failure. Today an Accounting `ErrorApi` arrives as an `HttpErrorResponse` (after
 * `caseConverterInterceptor`), and a Gateway `problem+json` as the `ApiError` that
 * `authInterceptor` builds. Once that interceptor also recognises the common contract, an
 * Accounting error arrives as an `ApiError` too, with its `code` in the problem: both are read.
 * `undefined` for anything else.
 */
function factsOf(error: unknown): FailureFacts | undefined {
  if (error instanceof ApiError) {
    const problem = asRecord(error.problem);
    const code = contractCode(problem);
    return compact({
      status: error.problem.status,
      code,
      slug: code ? undefined : (error.slug ?? undefined),
      requestId: asText(problem['requestId']),
      retryAfterSeconds:
        asSeconds(asRecord(problem['params'])['retryAfterSeconds']) ??
        asSeconds(problem['retryAfterSeconds']),
    });
  }
  if (error instanceof HttpErrorResponse) {
    const body = asRecord(error.error);
    return compact({
      status: error.status,
      code: contractCode(body),
      requestId: asText(body['requestId']) ?? asText(error.headers?.get('X-Request-Id')),
      retryAfterSeconds:
        asSeconds(asRecord(body['params'])['retryAfterSeconds']) ??
        asSeconds(error.headers?.get('Retry-After')),
    });
  }
  return undefined;
}

/**
 * Kind of a failure without an Accounting `code`: it came from the gateway, or nobody answered.
 * A 404 there is a route the gateway does not expose (feature flag off, or its allowlist), so
 * it reads as unavailable, unlike Accounting's own `ROUTE_NOT_FOUND`.
 */
function kindWithoutCode(status: number, slug: string | undefined): AccountingLoadErrorKind {
  if (status === 401) return 'session-expired';
  if (status === 403) return 'forbidden';
  if (slug === 'method-not-allowed') return 'client-error';
  if (UNAVAILABLE_STATUSES.has(status) || status === 404) return 'unavailable';
  return 'unknown';
}

/** Classifies an error of an Accounting call by its `code`, never by its message. */
export function toAccountingLoadError(error: unknown): AccountingLoadError {
  const facts = factsOf(error);
  if (!facts) {
    return { kind: 'unknown' };
  }
  const { slug, ...shown } = facts;
  const kind = facts.code
    ? (KIND_BY_CODE[facts.code] ?? 'unknown')
    : kindWithoutCode(facts.status, slug);
  return { kind, ...shown, ...(slug ? { code: slug } : {}) };
}

/**
 * Interceptor error type of each failure common to every service: the page shows the message
 * agreed for it (`errors.byType.<slug>`, the one `authInterceptor` uses) instead of its own copy.
 * The failures that only Accounting knows (no account, provisioning, inactive, busy) keep theirs.
 */
const GENERAL_SLUG_BY_KIND: Partial<Record<AccountingLoadErrorKind, ErrorTypeSlug>> = {
  'session-expired': 'not-authenticated',
  forbidden: 'access-denied',
  unavailable: 'service-unavailable',
};

/** i18n key of the interceptor message for a failure common to every service; else `undefined`. */
export function generalErrorMessageKey(kind: AccountingLoadErrorKind): string | undefined {
  const slug = GENERAL_SLUG_BY_KIND[kind];
  return slug ? errorMessageKey(slug) : undefined;
}

/** One instance the equipment save could not equip, as `PUT .../me/items/equipped` returns it. */
interface RejectedItem {
  code?: string;
  reason?: string;
}

/** Fallback mapping for older backend responses that only send `reason` without `code`. */
const REASON_TO_CODE: Readonly<Record<string, string>> = {
  ITEM_NOT_AVAILABLE: 'ACCOUNTING_ITEM_NOT_AVAILABLE',
  ITEM_NOT_OWNED_BY_STUDENT: 'ACCOUNTING_ITEM_NOT_OWNED',
  ITEM_NOT_OWNED: 'ACCOUNTING_ITEM_NOT_OWNED',
  PURCHASE_NOT_CONFIRMED: 'ACCOUNTING_ITEM_PURCHASE_NOT_CONFIRMED',
  ROW_NOT_ALLOWED: 'ACCOUNTING_ITEM_ROW_NOT_ALLOWED',
  DUPLICATE_EFFECT_IN_ROW: 'ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW',
};

/** Codes of a rejected item that have their own message (`accounting.inventory.rejected.<code>`). */
export const ITEM_REJECTION_CODES = [
  'ACCOUNTING_ITEM_NOT_AVAILABLE',
  'ACCOUNTING_ITEM_NOT_OWNED',
  'ACCOUNTING_ITEM_PURCHASE_NOT_CONFIRMED',
  'ACCOUNTING_ITEM_ROW_NOT_ALLOWED',
  'ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW',
] as const;

/**
 * Message key of an equipment save with rejected items: the one of their code when they all
 * share a known one, a general one otherwise.
 */
export function equipmentRejectionKey(rejected: readonly RejectedItem[]): string {
  const codes = new Set(
    rejected.map(item => item.code ?? (item.reason ? REASON_TO_CODE[item.reason] : undefined)),
  );
  const [only] = codes;
  return codes.size === 1 &&
    (ITEM_REJECTION_CODES as readonly (string | undefined)[]).includes(only)
    ? `accounting.inventory.rejected.${only}`
    : 'accounting.inventory.saveRejected';
}

/**
 * Message key of an equipment save that failed. A write is never retried by the front: the
 * student decides, so the message only says why.
 */
export function equipmentSaveErrorKey(error: unknown): string {
  switch (toAccountingLoadError(error).kind) {
    case 'busy':
      return 'accounting.inventory.saveBusy';
    case 'inactive':
      return 'accounting.inventory.saveInactive';
    default:
      return 'accounting.inventory.saveFailed';
  }
}
