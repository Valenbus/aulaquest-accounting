import es from '../../../../assets/i18n/es.json';
import type { BackendEquipmentRow } from './accounting-http/backend-accounting.dto';
import { AccountingItem, CourseAccounting } from './accounting.models';

/**
 * An item as Accounting reports it EQUIPPED: every unit in `row`. Units without instance ids get
 * the same made-up ids the backpack gives them (`unitIds`).
 */
function equippedIn(item: AccountingItem, row: BackendEquipmentRow): AccountingItem {
  const ids =
    item.instanceIds ?? Array.from({ length: item.quantity }, (_, i) => `${item.id}#${i}`);
  return { ...item, instanceRows: Object.fromEntries(ids.map(id => [id, row])) };
}

const ANGULAR_ITEMS = {
  scroll: {
    id: 'ang-1',
    scope: 'ALL',
    quantity: 1,
    name: 'Pergamino de pistas',
    art: { kind: 'chest', tier: 1 },
  },
  star: {
    id: 'ang-2',
    scope: 'ALL',
    quantity: 2,
    name: 'Estrella de bonus',
    art: { kind: 'xp-boost', tier: 1 },
    remainingUses: 2,
    maxCharges: 2,
  },
  clock: {
    id: 'ang-3',
    scope: 'THEORETICAL_ONLY',
    quantity: 1,
    name: 'Reloj de prórroga',
    art: { kind: 'chest', tier: 1 },
  },
  medal: {
    id: 'ang-5',
    scope: 'ALL',
    quantity: 1,
    name: 'Medalla de oratoria',
    art: { kind: 'chest', tier: 1 },
  },
  book: {
    id: 'ang-6',
    scope: 'THEORETICAL_ONLY',
    quantity: 1,
    name: 'Libro de Signals',
    art: { kind: 'chest', tier: 1 },
    description: 'Material extra',
  },
  chest: {
    id: 'ang-7',
    scope: 'ALL',
    usableInExams: false,
    quantity: 1,
    name: 'Cofre sorpresa',
    art: { kind: 'chest', tier: 1 },
  },
  shield: {
    id: 'ang-9',
    scope: 'ALL',
    quantity: 1,
    name: 'Escudo',
    art: { kind: 'shield', tier: 2 },
    kind: 'SHIELD',
    effect: 'ABSORB_FAILURE',
    remainingUses: 1,
    maxCharges: 2,
  },
  checklist: {
    id: 'ang-10',
    scope: 'PRACTICAL_ONLY',
    quantity: 1,
    name: 'Checklist',
    art: { kind: 'chest', tier: 1 },
  },
  toolbox: {
    id: 'ang-11',
    scope: 'PRACTICAL_ONLY',
    quantity: 2,
    name: 'Caja de herramientas',
    art: { kind: 'chest', tier: 1 },
  },
} satisfies Record<string, AccountingItem>;

const NODE_ITEMS = {
  shield: {
    id: 'node-1',
    scope: 'ALL',
    quantity: 1,
    name: 'Escudo de entrega',
    art: { kind: 'shield', tier: 2 },
    remainingUses: 1,
    maxCharges: 2,
  },
  fire: {
    id: 'node-2',
    scope: 'PRACTICAL_ONLY',
    quantity: 2,
    name: 'Racha de fuego',
    art: { kind: 'fire', tier: 1 },
  },
  search: {
    id: 'node-3',
    scope: 'THEORETICAL_ONLY',
    quantity: 1,
    name: 'Lupa de depuración',
    art: { kind: 'chest', tier: 1 },
  },
} satisfies Record<string, AccountingItem>;

const QA_ITEMS = {
  check: {
    id: 'qa-1',
    scope: 'PRACTICAL_ONLY',
    quantity: 1,
    name: 'Check doble',
    art: { kind: 'chest', tier: 1 },
  },
  bell: {
    id: 'qa-2',
    scope: 'ALL',
    quantity: 1,
    name: 'Campana de alerta',
    art: { kind: 'chest', tier: 1 },
  },
} satisfies Record<string, AccountingItem>;

/**
 * Test data only: the app never falls back to it. Three courses with items in every state:
 * `unlockedItems` are `AVAILABLE`, `equippedItems` `EQUIPPED` and `reservedItems`
 * `RESERVED` by a challenge in progress.
 */
export const COURSES_FIXTURE: CourseAccounting[] = [
  {
    courseId: 'course-angular-advanced',
    courseName: 'Angular Avanzado',
    level: 8,
    coins: 450,
    reservedCoins: 120,
    lives: 4,
    maxLives: 5,
    totalXp: 4540,
    currentXp: 340,
    levelXp: 700,
    backpack: { emblemText: 'A' },
    unlockedItems: [
      ANGULAR_ITEMS.star,
      ANGULAR_ITEMS.book,
      ANGULAR_ITEMS.chest,
      ANGULAR_ITEMS.checklist,
      ANGULAR_ITEMS.toolbox,
    ],
    equippedItems: [
      equippedIn(ANGULAR_ITEMS.scroll, 'PRACTICAL'),
      equippedIn(ANGULAR_ITEMS.clock, 'THEORETICAL'),
      equippedIn(ANGULAR_ITEMS.medal, 'PRACTICAL'),
    ],
    reservedItems: [ANGULAR_ITEMS.shield],
  },
  {
    courseId: 'course-node-api',
    courseName: 'Node API',
    level: 6,
    coins: 820,
    reservedCoins: 0,
    lives: 3,
    maxLives: 5,
    totalXp: 3510,
    currentXp: 510,
    levelXp: 600,
    backpack: { emblemText: 'JS' },
    unlockedItems: [NODE_ITEMS.fire, NODE_ITEMS.search],
    equippedItems: [equippedIn(NODE_ITEMS.shield, 'PRACTICAL')],
    reservedItems: [],
  },
  {
    courseId: 'course-testing-qa',
    courseName: 'Testing QA',
    level: 5,
    coins: 350,
    reservedCoins: 0,
    lives: 5,
    maxLives: 5,
    totalXp: 2120,
    currentXp: 120,
    levelXp: 500,
    backpack: { emblemIcon: 'check' },
    unlockedItems: [],
    equippedItems: [
      equippedIn(QA_ITEMS.check, 'PRACTICAL'),
      equippedIn(QA_ITEMS.bell, 'PRACTICAL'),
    ],
    reservedItems: [],
  },
];

/**
 * Spanish text of an i18n key, from the real dictionary; the key when it is missing. `{{ name }}`
 * placeholders are filled from `params`.
 */
export function translateEs(key: string, params: Record<string, string> = {}): string {
  const value = key
    .split('.')
    .reduce<unknown>(
      (node, part) => (node as Record<string, unknown> | undefined)?.[part],
      es as unknown,
    );
  return typeof value === 'string'
    ? value.replace(/\{\{\s*(\w+)\s*\}\}/g, (_, name: string) => params[name] ?? '')
    : key;
}

/** Day names of the movements list in Spanish. */
export const SPANISH_DAYS = { locale: 'es-AR', today: 'Hoy', yesterday: 'Ayer' };
