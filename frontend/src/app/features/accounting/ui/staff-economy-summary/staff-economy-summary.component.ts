import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  input,
  output,
  signal,
} from '@angular/core';

import {
  GenericButton,
  GenericButtonStyle,
  GenericCallout,
  GenericDisclosure,
  GenericIcon,
  GenericItemIcon,
  type GenericIconName,
  type ItemKind,
} from '@2026-p4-fe/ui';

import { I18nPort, TPipe } from '../../../../core/i18n';
import { HelpHintBesideTitleDirective } from '../../../../core/ui/help-hint/help-hint-beside-title.directive';
import { HelpHintComponent } from '../../../../core/ui/help-hint/help-hint.component';
import type { HelpTopic } from '../../../../core/ui/help-hint/help-hint.models';
import { MARKET_CATALOG_HELP_TOPICS } from '../../../marketplace/help-topics';
import type { MovementFilter, StaffEconomySummary } from '../../data-access/staff-economy';
import { STAFF_ECONOMY_HELP_TOPICS } from '../../help-topics';

/** Figures of the catalog card; null while the catalog has not answered. */
export interface CatalogFigures {
  offers: number;
  active: number;
  unitsSold: number;
  /** Null when Mercado did not answer with its sales. */
  coinsSpent: number | null;
}

interface SummaryRow {
  key: string;
  label: string;
  icon: GenericIconName;
  value: number | null;
  tone?: 'resource' | 'good' | 'bad';
  help?: HelpTopic;
  /**
   * Most decimals the figure shows, never padded with zeros; 0 when left out. Coins take two, like
   * the balance they come from; the lives average takes one; every other figure is a whole number.
   */
  fractionDigits?: number;
}

/** Coins are held as `DECIMAL(12,2)`, so a figure in coins shows up to two decimals. */
const COIN_FRACTION_DIGITS = 2;
/** Lives are whole, so their average needs only one decimal. */
const LIVES_AVERAGE_FRACTION_DIGITS = 1;

interface SummaryCard {
  key: 'coins' | 'lives' | 'items' | 'catalog';
  /** The game sprite beside the title: a coin, a heart, a shield or a potion. */
  art: ItemKind;
  title: string;
  help?: HelpTopic;
  rows: SummaryRow[];
  filter: MovementFilter;
  link: string;
  failed: boolean;
}

/**
 * Cards beside the movements: coins, lives, items and the catalog. Closed, each one shows its main
 * figure, the first of its rows; open, all of them and a link that narrows the table to its
 * movements. A missing figure reads as a dash, never as 0.
 */
@Component({
  selector: 'app-staff-economy-summary',
  imports: [
    GenericButton,
    GenericButtonStyle,
    GenericCallout,
    GenericDisclosure,
    GenericIcon,
    GenericItemIcon,
    HelpHintBesideTitleDirective,
    HelpHintComponent,
    TPipe,
  ],
  templateUrl: './staff-economy-summary.component.html',
  styleUrl: './staff-economy-summary.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StaffEconomySummaryComponent {
  private readonly i18n = inject(I18nPort);

  readonly summary = input<StaffEconomySummary | undefined>(undefined);
  readonly summaryFailed = input(false);
  readonly catalog = input<CatalogFigures | undefined>(undefined);
  readonly catalogFailed = input(false);

  readonly filterPicked = output<MovementFilter>();
  readonly retrySummary = output<void>();
  readonly retryCatalog = output<void>();

  /** The card showing its detail: one at a time, so all of them fit beside the table. */
  protected readonly openCard = signal<SummaryCard['key'] | null>('coins');

  protected toggle(key: SummaryCard['key'], open: boolean): void {
    if (open) this.openCard.set(key);
    else if (this.openCard() === key) this.openCard.set(null);
  }

  protected readonly cards = computed<SummaryCard[]>(() => {
    this.i18n.lang();
    const text = (key: string): string => this.i18n.t(`accounting.staffEconomy.summary.${key}`);
    const { coins, lives, items } = this.summary() ?? {};
    const catalog = this.catalog();
    const help = STAFF_ECONOMY_HELP_TOPICS;
    return [
      {
        key: 'coins',
        art: 'coin',
        title: this.i18n.t('accounting.movements.resources.coins'),
        filter: 'coins',
        link: text('seeCoins'),
        failed: this.summaryFailed(),
        rows: [
          inCoins(
            row('inCirculation', text('inCirculation'), 'coin', coins?.inCirculation, 'resource'),
          ),
          inCoins(row('earned', text('earned'), 'trending-up', coins?.earned, 'good')),
          inCoins(row('spent', text('spent'), 'arrow-down', coins?.spent, 'bad', help.spent)),
          inCoins(
            row('reserved', text('reserved'), 'lock', coins?.reserved, undefined, help.reserved),
          ),
          inCoins(row('coinsAverage', text('average'), 'users', coins?.averagePerStudent)),
        ],
      },
      {
        key: 'lives',
        art: 'heart',
        title: this.i18n.t('accounting.movements.resources.lives'),
        filter: 'lives',
        link: text('seeLives'),
        failed: this.summaryFailed(),
        rows: [
          row('lost', text('lost'), 'heart', lives?.lostTotal, 'resource', help.lost),
          {
            ...row('livesAverage', text('average'), 'users', lives?.averagePerStudent),
            fractionDigits: LIVES_AVERAGE_FRACTION_DIGITS,
          },
          row('noLives', text('withoutLives'), 'alert', lives?.studentsWithoutLives, 'bad'),
        ],
      },
      {
        key: 'items',
        art: 'shield',
        title: this.i18n.t('accounting.movements.resources.items'),
        help: help.items,
        filter: 'items',
        link: text('seeItems'),
        failed: this.summaryFailed(),
        rows: [
          row('available', text('available'), 'backpack', items?.available, 'resource'),
          row('equipped', text('equipped'), 'swords', items?.equipped),
          row('reservedItems', text('inUse'), 'clock', items?.reserved),
          row('consumed', text('consumed'), 'check', items?.consumed),
          row('revoked', text('revoked'), 'close', items?.revoked, 'bad'),
        ],
      },
      {
        key: 'catalog',
        art: 'xp-boost',
        title: this.i18n.t('marketplace.professor.catalogHelp.catalog.title'),
        help: MARKET_CATALOG_HELP_TOPICS.catalog,
        filter: 'purchase',
        link: text('seeMarket'),
        failed: this.catalogFailed(),
        rows: [
          row('offers', this.i18n.t('marketplace.manage.statOffers'), 'bag', catalog?.offers),
          row(
            'active',
            this.i18n.t('marketplace.manage.statActive'),
            'check',
            catalog?.active,
            'good',
          ),
          row('sold', this.i18n.t('marketplace.manage.statSold'), 'users', catalog?.unitsSold),
          inCoins(
            row(
              'coinsSpent',
              this.i18n.t('marketplace.manage.statCoins'),
              'coin',
              catalog?.coinsSpent,
              undefined,
              MARKET_CATALOG_HELP_TOPICS.catalogSpent,
            ),
          ),
        ],
      },
    ];
  });

  protected figure(row: SummaryRow): string {
    if (row.value === null) return '—';
    return new Intl.NumberFormat(this.i18n.locale(), {
      maximumFractionDigits: row.fractionDigits ?? 0,
    }).format(row.value);
  }

  protected retry(card: SummaryCard): void {
    if (card.key === 'catalog') this.retryCatalog.emit();
    else this.retrySummary.emit();
  }
}

function row(
  key: string,
  label: string,
  icon: GenericIconName,
  value: number | null | undefined,
  tone?: SummaryRow['tone'],
  help?: HelpTopic,
): SummaryRow {
  return { key, label, icon, value: value ?? null, tone, help };
}

/** The row of a figure in coins, which shows its cents. */
function inCoins(summaryRow: SummaryRow): SummaryRow {
  return { ...summaryRow, fractionDigits: COIN_FRACTION_DIGITS };
}
