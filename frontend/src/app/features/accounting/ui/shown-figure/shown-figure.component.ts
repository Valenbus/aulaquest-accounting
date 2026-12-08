import { ChangeDetectionStrategy, Component, input } from '@angular/core';

import type { ShownFigure } from '../../data-access/shown-figure';

/**
 * A figure of the wallet as its card writes it. When it was capped ("999.999+") the screen shows
 * the cap, screen readers read the whole figure and hovering it shows the whole figure too.
 */
@Component({
  selector: 'app-shown-figure',
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { '[attr.title]': 'figure().capped ? figure().full : null' },
  template: `
    @if (figure().capped) {
      <span aria-hidden="true">{{ figure().shown }}</span>
      <span class="tpi-sr-only">{{ figure().full }}</span>
    } @else {
      {{ figure().shown }}
    }
  `,
})
export class ShownFigureComponent {
  readonly figure = input.required<ShownFigure>();
}
