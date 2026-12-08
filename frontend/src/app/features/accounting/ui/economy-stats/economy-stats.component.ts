import { ChangeDetectionStrategy, Component, computed, inject, input, output } from '@angular/core';
import { RouterLink } from '@angular/router';

import {
  GenericButton,
  GenericButtonStyle,
  GenericIcon,
  GenericItemIcon,
  GenericProgress,
} from '@2026-p4-fe/ui';

import type {
  MovementResource,
  MovementResourceFilter,
} from '../../data-access/accounting-movements';
import type { CourseAccounting } from '../../data-access/accounting.models';
import { I18nPort, TPipe } from '../../../../core/i18n';
import { RegionalFormatService } from '../../../../core/format';
import { HelpHintComponent } from '../../../../core/ui/help-hint/help-hint.component';
import { ACCOUNTING_HELP_TOPICS } from '../../help-topics';
import { shownFigure, type ShownFigure } from '../../data-access/shown-figure';
import { ShownFigureComponent } from '../shown-figure/shown-figure.component';

/**
 * One row with the lives and the XP of the student in one course. Both double as the filter of the
 * movements: the cell of the active filter is marked and its action clears it. The coins have a
 * card of their own, above this row. The XP is Roadmap's and the lives are Accounting's, but the
 * student reads them together, so they share the row and the list they filter. The AI credits
 * are LLM's: their cell shows only when LLM gave a figure, and leads to "Mis créditos de IA"
 * instead of filtering, because they never reach these movements (only the coins they cost do).
 * That link is an `<a genericButton>`, so the rules that place the filter buttons name it too.
 */
@Component({
  selector: 'app-economy-stats',
  imports: [
    TPipe,
    RouterLink,
    GenericButton,
    GenericButtonStyle,
    GenericIcon,
    GenericItemIcon,
    GenericProgress,
    HelpHintComponent,
    ShownFigureComponent,
  ],
  template: `
    <section class="strip" [attr.aria-label]="'accounting.stats.ariaLabel' | t">
      <article class="res lives" [class.active]="active() === 'lives'">
        <span class="res-ico" aria-hidden="true">
          <generic-item-icon kind="heart" [size]="26" />
        </span>
        <div class="res-top">
          <div class="res-name">
            <h3 class="res-k">{{ 'accounting.stats.lives' | t }}</h3>
            <app-help-hint [topic]="help.lives" />
          </div>
          <generic-button variant="ghost" size="sm" (click)="toggle('lives')">
            {{ filterLabel('lives') | t }}
          </generic-button>
        </div>
        <div class="res-v">
          <generic-progress
            [hearts]="true"
            [value]="course().lives"
            [max]="course().maxLives"
            [label]="'accounting.stats.lives' | t"
            size="sm"
          />
          <span class="res-num">{{ course().lives }}/{{ course().maxLives }}</span>
        </div>
      </article>

      <article class="res xp" [class.active]="active() === 'xp'">
        <!-- The icon, the name over the total, a rule, the level (amount and bar over the level
             line) and the filter link last. -->
        <span class="res-ico" aria-hidden="true">
          <generic-icon name="star" [size]="22" />
        </span>
        <div class="xp-total">
          <div class="res-name">
            <h3 class="res-k">{{ 'accounting.stats.xp' | t }}</h3>
          </div>
          @if (course().xpUnavailable) {
            <span class="res-num">-</span>
          } @else {
            <span class="res-num"><app-shown-figure [figure]="totalXp()" /></span>
          }
        </div>
        <div class="xp-body">
          @if (course().xpUnavailable) {
            <p class="res-sub">{{ 'accounting.stats.xpUnavailable' | t }}</p>
          } @else {
            <!--
                ui-review: GenericXpBar renders the amount, the bar and its caption as one block, so
                the strip cannot place the amount beside the bar and the level line under them.
                GenericProgress draws the same bar, and the amount goes through i18n.
              -->
            <div class="xp-progress">
              <span class="xp-amount">
                <b>{{ currentXp() }}</b>
                / {{ levelXp() }} {{ 'accounting.stats.xp' | t }}
              </span>
              <generic-progress
                class="xp-bar"
                size="sm"
                tone="primary"
                [value]="course().currentXp"
                [max]="course().levelXp"
                [ariaLabel]="xpBarLabel()"
              />
            </div>
            <p class="res-sub xp-level">{{ levelLine() }}</p>
          }
        </div>
        <generic-button class="xp-link" variant="ghost" size="sm" (click)="toggle('xp')">
          {{ filterLabel('xp') | t }}
        </generic-button>
      </article>

      @if (aiCredits(); as credits) {
        <article class="res ai">
          <span class="res-ico" aria-hidden="true">
            <generic-item-icon kind="ai-token" [size]="26" />
          </span>
          <div class="res-top">
            <div class="res-name">
              <h3 class="res-k">{{ 'accounting.stats.aiCredits' | t }}</h3>
            </div>
            @if (aiCreditsLink(); as link) {
              <a genericButton variant="ghost" size="sm" [routerLink]="link">
                {{ 'accounting.stats.aiCreditsDetail' | t }}
              </a>
            }
          </div>
          <div>
            <p class="res-num"><app-shown-figure [figure]="credits" /></p>
          </div>
        </article>
      }
    </section>
  `,
  styleUrl: './economy-stats.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class EconomyStatsComponent {
  readonly course = input.required<CourseAccounting>();
  /** Resource the movements are filtered by, so its cell is marked. */
  readonly active = input<MovementResourceFilter>('all');
  /**
   * AI credits the student can use, from LLM, as the cell shows them (capped at "999.999+" like
   * the XP and the coins); null leaves the cell out.
   */
  readonly aiCredits = input<ShownFigure | null>(null);
  /** Route of "Mis créditos de IA" for the course; null leaves the link out. */
  readonly aiCreditsLink = input<readonly string[] | null>(null);

  /** Emitted with the resource to filter the movements by, or `all` to clear the filter. */
  readonly filter = output<MovementResourceFilter>();

  /** Help of the lives. XP has none: Accounting does not handle it. */
  protected readonly help = ACCOUNTING_HELP_TOPICS;

  private readonly i18n = inject(I18nPort);
  /** Numbers follow the language the user picked. */
  private readonly regionalFormat = inject(RegionalFormatService);

  /** The total as the cell shows it: past the cap it reads "999.999+" so it never overflows. */
  protected readonly totalXp = computed(() =>
    shownFigure(this.course().totalXp, value => this.regionalFormat.number(value)),
  );
  protected readonly missingXp = computed(() =>
    this.regionalFormat.number(Math.max(this.course().levelXp - this.course().currentXp, 0)),
  );

  /**
   * Level line under the XP bar. The last level of the curve has no next one: its bar is drawn
   * full and the line says it is the top level.
   */
  protected readonly levelLine = computed(() => {
    const { level, currentXp, levelXp } = this.course();
    this.i18n.lang();
    return currentXp < levelXp
      ? this.i18n.t('accounting.stats.levelProgress', {
          level,
          missing: this.missingXp(),
          next: level + 1,
        })
      : this.i18n.t('accounting.stats.levelMax', { level });
  });

  /** The XP of the level and its goal, capped like the total so they never run out of the cell. */
  protected readonly currentXp = computed(
    () => shownFigure(this.course().currentXp, value => this.regionalFormat.number(value)).shown,
  );
  protected readonly levelXp = computed(
    () => shownFigure(this.course().levelXp, value => this.regionalFormat.number(value)).shown,
  );

  /** Accessible name of the XP bar, in the active language. */
  protected readonly xpBarLabel = computed(() => {
    this.i18n.lang();
    return `${this.i18n.t('accounting.stats.xpBar')}: ${this.currentXp()} / ${this.levelXp()}`;
  });

  protected filterLabel(resource: MovementResource): string {
    return this.active() === resource
      ? 'accounting.stats.clearFilter'
      : 'accounting.stats.filterMovements';
  }

  protected toggle(resource: MovementResource): void {
    this.filter.emit(this.active() === resource ? 'all' : resource);
  }
}
