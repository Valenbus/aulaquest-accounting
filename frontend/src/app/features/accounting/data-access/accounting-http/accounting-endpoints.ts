/**
 * Paths of the Accounting microservice, relative to `environment.apiUrl`
 * (`HttpGenericService` prepends it). The gateway exposes the service as
 * `/api/accounting/**`, without a version segment.
 *
 * Every endpoint is scoped to one course: accounts are per student and course. All are GETs
 * but the equipment selection, a PUT, and the coin grants, a POST.
 * `/me` endpoints take the student from the gateway identity (`X-User-Id`).
 */
const accounts = (courseId: string): string =>
  `/accounting/courses/${encodeURIComponent(courseId)}/accounts`;

const student = (courseId: string, studentId: string): string =>
  `${accounts(courseId)}/${encodeURIComponent(studentId)}`;

export const ACCOUNTING_ENDPOINTS = {
  /** STUDENT: own balance and lives. */
  myAccount: (courseId: string): string => `${accounts(courseId)}/me`,
  /** STUDENT: own item instances, in any state. */
  myItems: (courseId: string): string => `${accounts(courseId)}/me/items`,
  /** STUDENT: own coins movements, paged. */
  myCoinsMovements: (courseId: string): string => `${accounts(courseId)}/me/coins-movements`,
  /** STUDENT: own lives movements, paged. */
  myLivesMovements: (courseId: string): string => `${accounts(courseId)}/me/lives-movements`,
  /** STUDENT: own item movements (purchases, charges, revocations), paged. */
  myItemsMovements: (courseId: string): string => `${accounts(courseId)}/me/items-movements`,
  /** STUDENT: own coins, lives and items in one list, filtered and paged. */
  myMovements: (courseId: string): string => `${accounts(courseId)}/me/movements`,
  /** STUDENT: own totals of a period. */
  myEconomySummary: (courseId: string): string => `${accounts(courseId)}/me/economy-summary`,
  /** STUDENT (PUT): replaces the whole set of own equipped item instances. */
  myEquippedItems: (courseId: string): string => `${accounts(courseId)}/me/items/equipped`,

  /** ADMIN, PROFESSOR: balance and lives of a student. */
  studentAccount: (courseId: string, studentId: string): string => student(courseId, studentId),
  /** PROFESSOR of the cohort, ADMIN, GESTOR: totals of one student of the cohort. */
  studentEconomySummary: (courseId: string, studentId: string): string =>
    `/accounting/courses/${encodeURIComponent(courseId)}/economy/students/${encodeURIComponent(studentId)}/summary`,
  /** ADMIN: item instances of a student. */
  studentItems: (courseId: string, studentId: string): string =>
    `${student(courseId, studentId)}/items`,
  /** ADMIN: item history of a student, paged. */
  studentItemsHistory: (courseId: string, studentId: string): string =>
    `${student(courseId, studentId)}/items-history`,
  /** ADMIN: coins movements of a student, paged. */
  studentCoinsMovements: (courseId: string, studentId: string): string =>
    `${student(courseId, studentId)}/coins-movements`,
  /** ADMIN: lives movements of a student, paged. */
  studentLivesMovements: (courseId: string, studentId: string): string =>
    `${student(courseId, studentId)}/lives-movements`,

  /** PROFESSOR of the cohort, ADMIN (POST): credits or debits coins by hand to some students. */
  coinGrants: (courseId: string): string =>
    `/accounting/courses/${encodeURIComponent(courseId)}/coin-grants`,
  /**
   * PROFESSOR of the cohort, ADMIN: the coins of some accounts of the cohort, by status. Says why
   * nobody could receive an adjustment, since that 422 names no student.
   */
  courseBalances: (courseId: string): string => `${accounts(courseId)}/balances`,
  /** ADMIN: every manual adjustment of the organization, one entry per student, paged. */
  organizationCoinGrantEntries: (): string => '/accounting/coin-grants/entries',
  /** ADMIN: what they may adjust before picking a course, and whether they may void; 403 if not. */
  organizationCoinGrantPolicy: (): string => '/accounting/coin-grants/policy',
  /** PROFESSOR of the cohort, ADMIN: what they may adjust; 403 for anyone else. */
  coinGrantPolicy: (courseId: string): string =>
    `/accounting/courses/${encodeURIComponent(courseId)}/coin-grants/policy`,
  /** ADMIN, or the PROFESSOR who made it (POST): voids one entry of a manual adjustment. */
  voidCoinGrantEntry: (courseId: string, ledgerEntryId: string): string =>
    `/accounting/courses/${encodeURIComponent(courseId)}/coin-grants/entries/${encodeURIComponent(ledgerEntryId)}/void`,
} as const;
