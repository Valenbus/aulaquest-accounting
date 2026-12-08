import { Injectable, computed, inject } from '@angular/core';

import type { CourseStats } from '../../../core/ui/course-card/course-card.component';
import { AccountingService } from './accounting.service';

/**
 * What the course cards show about the student, from the balances `AccountingService` already
 * reads: coins and lives. The XP is not part of those balances, so it stays `null` and the card
 * draws it as a grey dash. A course without a balance has no entry at all.
 */
@Injectable({ providedIn: 'root' })
export class CourseStatsService {
  private readonly accounting = inject(AccountingService);

  /** Stats per course id (the cohort id of the cards). */
  readonly statsByCourse = computed(() => {
    const accounting = this.accounting.userAccounting;
    const courses = accounting.hasValue() ? accounting.value().courses : [];
    return new Map<string, CourseStats>(
      courses.map(course => [
        course.courseId,
        { xp: null, coins: course.coins, lives: course.lives, maxLives: course.maxLives },
      ]),
    );
  });
}
