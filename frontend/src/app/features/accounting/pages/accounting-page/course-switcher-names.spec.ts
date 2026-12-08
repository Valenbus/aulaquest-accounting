import { registerLocaleData } from '@angular/common';
import localeEsAr from '@angular/common/locales/es-AR';
import { TestBed } from '@angular/core/testing';
import { beforeAll, describe, expect, it } from 'vitest';

import { RegionalFormatService } from '../../../../core/format';
import {
  DEFAULT_SYSTEM_SETTINGS,
  SystemSettingsService,
} from '../../../../core/config/system-settings';
import { createSystemSettingsStub } from '../../../../core/config/system-settings/system-settings.testing';
import { spanishI18n } from '../../../../core/i18n/i18n-testing';
import { CourseRef } from '../../data-access/accounting.models';
import { courseSwitcherNames } from './course-switcher-names';

function course(
  courseId: string,
  courseName: string,
  startDate?: string,
  endDate?: string,
): CourseRef {
  return { courseId, courseName, startDate, endDate } as CourseRef;
}

const GESTION = 'Gestión de Desarrollo de Software';

/** The real regional formatter over stubbed system settings, so the dates follow SYS-03. */
function setup(dateTimeFormat?: string): RegionalFormatService {
  const settings = createSystemSettingsStub();
  if (dateTimeFormat) settings.settings.set({ ...DEFAULT_SYSTEM_SETTINGS, dateTimeFormat });
  TestBed.configureTestingModule({
    providers: [{ provide: SystemSettingsService, useValue: settings }],
  });
  return TestBed.inject(RegionalFormatService);
}

describe('courseSwitcherNames', () => {
  beforeAll(() => registerLocaleData(localeEsAr, 'es-AR'));

  it('adds the dates to the cohorts of a subject the student takes twice', () => {
    const names = courseSwitcherNames(spanishI18n(), setup(), [
      course('a', GESTION, '2026-10-14', '2026-11-14'),
      course('b', 'Programacion IV', '2026-10-13', '2026-12-30'),
      course('c', GESTION, '2026-10-13', '2026-12-11'),
    ]);

    expect(names).toEqual([
      { id: 'a', name: `${GESTION} · 14/10/2026 – 14/11/2026` },
      { id: 'b', name: 'Programacion IV' },
      { id: 'c', name: `${GESTION} · 13/10/2026 – 11/12/2026` },
    ]);
  });

  it('keeps every name as it is when none repeats', () => {
    const names = courseSwitcherNames(spanishI18n(), setup(), [
      course('a', GESTION, '2026-10-14', '2026-11-14'),
      course('b', 'Programacion IV', '2026-10-13', '2026-12-30'),
    ]);

    expect(names.map(entry => entry.name)).toEqual([GESTION, 'Programacion IV']);
  });

  it('writes the dates with the date part of SYS-03', () => {
    const [first] = courseSwitcherNames(spanishI18n(), setup('yyyy-MM-dd HH:mm'), [
      course('a', GESTION, '2026-10-14', '2026-11-14'),
      course('c', GESTION, '2026-10-13', '2026-12-11'),
    ]);

    expect(first.name).toBe(`${GESTION} · 2026-10-14 – 2026-11-14`);
  });

  it('keeps the name of a repeated course that brings no dates', () => {
    const names = courseSwitcherNames(spanishI18n(), setup(), [
      course('a', GESTION),
      course('c', GESTION, '2026-10-13', '2026-12-11'),
    ]);

    expect(names.map(entry => entry.name)).toEqual([
      GESTION,
      `${GESTION} · 13/10/2026 – 11/12/2026`,
    ]);
  });

  it('reads each date as its calendar day, whatever the time zone', () => {
    const [first] = courseSwitcherNames(spanishI18n(), setup(), [
      course('a', GESTION, '2026-01-01', '2026-03-31'),
      course('c', GESTION, '2026-04-01', '2026-06-30'),
    ]);

    expect(first.name).toBe(`${GESTION} · 01/01/2026 – 31/03/2026`);
  });

  it('adds no dates to two cohorts of one subject that have names of their own', () => {
    const names = courseSwitcherNames(spanishI18n(), setup(), [
      course('865d70ba', 'Programacion 5', '2026-10-26', '2027-02-26'),
      course('42348ac6', 'Arquitectura de sistemas operativos', '2026-10-18', '2027-01-10'),
    ]);

    expect(names).toEqual([
      { id: '865d70ba', name: 'Programacion 5' },
      { id: '42348ac6', name: 'Arquitectura de sistemas operativos' },
    ]);
  });

  it('adds no dates to two cohorts of one subject with the same dates and names of their own', () => {
    const names = courseSwitcherNames(spanishI18n(), setup(), [
      course('b453bf09', 'ACC 1', '2026-10-31', '2027-02-28'),
      course('67fdba2e', 'ACC 2', '2026-10-31', '2027-02-28'),
    ]);

    expect(names).toEqual([
      { id: 'b453bf09', name: 'ACC 1' },
      { id: '67fdba2e', name: 'ACC 2' },
    ]);
  });

  it('adds the dates to two cohorts given the same name', () => {
    const names = courseSwitcherNames(spanishI18n(), setup(), [
      course('a', 'Programacion 5', '2026-10-26', '2027-02-26'),
      course('b', 'Programacion 5', '2026-10-18', '2027-01-10'),
    ]);

    expect(names.map(entry => entry.name)).toEqual([
      'Programacion 5 · 26/10/2026 – 26/02/2027',
      'Programacion 5 · 18/10/2026 – 10/01/2027',
    ]);
  });

  it('shows the full year for cohorts that start in different years', () => {
    const names = courseSwitcherNames(spanishI18n(), setup(), [
      course('a', GESTION, '2025-10-13', '2025-12-11'),
      course('c', GESTION, '2026-10-13', '2026-12-11'),
    ]);

    expect(names.map(entry => entry.name)).toEqual([
      `${GESTION} · 13/10/2025 – 11/12/2025`,
      `${GESTION} · 13/10/2026 – 11/12/2026`,
    ]);
  });
});
