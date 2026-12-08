import { ChangeDetectionStrategy, Component, input } from '@angular/core';
import { RouterOutlet } from '@angular/router';

import { ManageMarketNavComponent } from '../../../marketplace/pages/manage-market-nav/manage-market-nav.component';

/**
 * "Movimientos" of a course, a tab of the professor's market: the economy of the course (coins,
 * lives and items) under the market tabs. The course layout draws the course header and the
 * switcher of the courses the person teaches, as for every other section of the market.
 */
@Component({
  selector: 'app-staff-movements-shell',
  imports: [ManageMarketNavComponent, RouterOutlet],
  templateUrl: './staff-movements-shell.component.html',
  styleUrl: './staff-movements-shell.component.css',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class StaffMovementsShellComponent {
  /** Route param `:courseId` bound via `withComponentInputBinding`. */
  readonly courseId = input.required<string>();
}
