import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';
import { Params, RouterLink } from '@angular/router';

import { GenericButtonStyle, GenericIcon, GenericItemIcon } from '@2026-p4-fe/ui';

import { RegionalFormatService } from '../../../../core/format';
import { TPipe } from '../../../../core/i18n';
import { HelpHintComponent } from '../../../../core/ui/help-hint/help-hint.component';
import { ACCOUNTING_HELP_TOPICS } from '../../help-topics';
import { shownFigure } from '../../data-access/shown-figure';
import { ShownFigureComponent } from '../shown-figure/shown-figure.component';

/**
 * Highlighted card with the coins of the student in one course: the ones available, and the
 * reserved ones (held by auction bids or purchases in progress). It leads to the movements of
 * coins. It only draws what the page gives it.
 *
 * ui-review: GenericWallet is an inline chip of the size of its text, and this card needs the
 * balance as the largest figure of the screen, so the amount is drawn here with the kit's coin
 * icon and the retro face of the kit, larger than the figures of the strip of resources.
 */
@Component({
  selector: 'app-student-wallet-hero',
  imports: [
    TPipe,
    RouterLink,
    GenericButtonStyle,
    GenericIcon,
    GenericItemIcon,
    HelpHintComponent,
    ShownFigureComponent,
  ],
  template: `
    <section class="hero" [attr.aria-label]="'accounting.wallet.heroLabel' | t">
      <div class="available">
        <div class="name">
          <h2 class="label">{{ 'accounting.stats.coins' | t }}</h2>
          <app-help-hint [topic]="help.coins" />
        </div>
        <p class="amount">
          <generic-item-icon kind="coin" [size]="32" />
          <span class="num"><app-shown-figure [figure]="coinsText()" /></span>
        </p>
        <p class="note">{{ 'accounting.wallet.onlyHere' | t: { course: courseName() } }}</p>
      </div>

      <div class="reserved">
        <div class="reserved-content">
          <span class="reserved-ico" aria-hidden="true">
            <generic-icon name="lock" [size]="22" />
          </span>
          <div class="reserved-body">
            <div class="name">
              <h2 class="label">{{ 'accounting.stats.reservedCoins' | t }}</h2>
              <app-help-hint [topic]="help.auctionCoins" />
            </div>
            <p class="num reserved-num"><app-shown-figure [figure]="reservedText()" /></p>
          </div>
        </div>

        <a
          genericButton
          class="see"
          variant="primary"
          size="sm"
          [routerLink]="movementsLink()"
          [queryParams]="movementsParams()"
        >
          {{ 'accounting.wallet.seeMovements' | t }}
          <generic-icon name="arrow-right" [size]="16" />
        </a>
      </div>
    </section>
  `,
  styleUrl: './student-wallet-hero.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StudentWalletHeroComponent {
  /** Name of the course the coins belong to. */
  readonly courseName = input.required<string>();
  /** Coins the student can spend. */
  readonly coins = input.required<number>();
  /** Coins held by auction bids or purchases in progress. */
  readonly reservedCoins = input(0);
  /** Route of the movements of coins. */
  readonly movementsLink = input.required<string>();
  /** Query params of the movements of coins, with the course and the filter by coins. */
  readonly movementsParams = input<Params>({});

  /** Help of the available and the reserved coins, the same texts as the strip of resources. */
  protected readonly help = ACCOUNTING_HELP_TOPICS;

  private readonly regionalFormat = inject(RegionalFormatService);

  /** Numbers follow the language the user picked; past the cap they read "999.999+". */
  protected readonly coinsText = computed(() =>
    shownFigure(this.coins(), value => this.regionalFormat.number(value)),
  );
  protected readonly reservedText = computed(() =>
    shownFigure(this.reservedCoins(), value => this.regionalFormat.number(value)),
  );
}
