import { ChangeDetectionStrategy, Component, computed, inject, input } from '@angular/core';

import { GenericIcon } from '@2026-p4-fe/ui';

import { CourseBackpack } from '../../data-access/accounting.models';
import { I18nPort } from '../../../../core/i18n';

/**
 * Course backpack illustration. Uses `backpack.imageUrl` when a definitive asset
 * exists; otherwise draws an open pixel-art backpack in the accent the user picked
 * (`--accent-primary-fill`), with a text on the front pocket: `emblem` when set (e.g. how many
 * items are equipped), else the course emblem (library icon or short text).
 */
@Component({
  selector: 'app-accounting-backpack',
  imports: [GenericIcon],
  templateUrl: './accounting-backpack.component.html',
  styleUrl: './accounting-backpack.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class AccountingBackpackComponent {
  readonly backpack = input.required<CourseBackpack>();
  /** Text for the front pocket, over the course emblem; the 3D backpack shows the same. */
  readonly emblem = input<string | null>(null);
  /** Accessible label; a translated default when not set. */
  readonly label = input<string>();

  private readonly i18n = inject(I18nPort);

  protected readonly ariaLabel = computed(() => {
    this.i18n.lang();
    return this.label() ?? this.i18n.t('accounting.backpack.label');
  });
}
