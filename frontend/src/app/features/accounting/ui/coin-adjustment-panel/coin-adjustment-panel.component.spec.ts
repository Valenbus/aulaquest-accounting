import { ComponentFixture, TestBed } from '@angular/core/testing';

import { provideFakeI18n } from '../../../../core/i18n/i18n-testing';
import type { CoinAdjustmentDraft, CoinGrantPolicy } from '../../data-access/coin-adjustment';
import type { StaffStudent } from '../../data-access/staff-economy';
import { CoinAdjustmentPanelComponent } from './coin-adjustment-panel.component';

const STUDENTS: StaffStudent[] = [
  { userId: 'u1', name: 'Pérez, Ana', studentNumber: '412345' },
  { userId: 'u2', name: 'Gómez, Luis', studentNumber: '409871' },
  { userId: 'u3', name: 'Díaz, Sofía', studentNumber: '400001' },
];

const POLICY: CoinGrantPolicy = {
  allowedTargets: ['SINGLE', 'SELECTED'],
  debitEnabled: true,
  maxAmount: 100,
  maxStudents: null,
  concepts: [
    {
      code: 'CLASS_PARTICIPATION',
      label: 'Participación en clase',
      operations: ['CREDIT'],
      requiresReason: false,
    },
    {
      code: 'CREDIT_CORRECTION',
      label: 'Corrección de una acreditación',
      operations: ['DEBIT'],
      requiresReason: false,
    },
    { code: 'OTHER', label: 'Otro motivo', operations: ['CREDIT', 'DEBIT'], requiresReason: true },
  ],
};

/** The panel through its protected API, as the template drives it. */
interface PanelApi {
  search: { set(value: string): void };
  amountText: { (): string; set(value: string): void };
  description: { set(value: string): void };
  conceptCode(): string;
  pickConcept(code: string): void;
  pickMode(id: string): void;
  toggle(id: string, checked: boolean): void;
  toggleAll(checked: boolean): void;
  submit(): void;
  canSubmit(): boolean;
  needsDescription(): boolean;
  conceptOptions(): { value: string; label: string }[];
  tabs(): { id: string }[];
  visible(): StaffStudent[];
  allSelected(): boolean;
  selectedCount(): number;
  amountError(): string;
  descriptionError(): string;
  missingKeys(): string[];
  studentsError(): string;
}

describe('CoinAdjustmentPanelComponent', () => {
  let fixture: ComponentFixture<CoinAdjustmentPanelComponent>;
  let panel: PanelApi;
  let drafts: CoinAdjustmentDraft[];

  const host = (): HTMLElement => fixture.nativeElement as HTMLElement;

  async function render(
    policy: CoinGrantPolicy = POLICY,
    preselected: string[] = [],
  ): Promise<void> {
    await TestBed.configureTestingModule({
      imports: [CoinAdjustmentPanelComponent],
      providers: [provideFakeI18n()],
    }).compileComponents();
    fixture = TestBed.createComponent(CoinAdjustmentPanelComponent);
    fixture.componentRef.setInput('policy', policy);
    fixture.componentRef.setInput('students', STUDENTS);
    fixture.componentRef.setInput('preselected', preselected);
    panel = fixture.componentInstance as unknown as PanelApi;
    drafts = [];
    fixture.componentInstance.submitted.subscribe(draft => drafts.push(draft));
    fixture.detectChanges();
  }

  function fill(amount = '50', concept = 'CLASS_PARTICIPATION'): void {
    panel.pickConcept(concept);
    panel.amountText.set(amount);
  }

  it('lists every student with a checkbox', async () => {
    await render();
    // The students and, first, the row that picks them all.
    expect(host().querySelectorAll('.list li').length).toBe(4);
    expect(host().querySelector('.list li.select-all')?.textContent).toContain(
      'accounting.coinAdjustment.students.selectAll',
    );
    expect(host().textContent).toContain('Pérez, Ana');
  });

  it('filters by name or student number, without accents, keeping the selection', async () => {
    await render();
    panel.toggle('u1', true);
    panel.search.set('diaz');
    expect(panel.visible().map(student => student.userId)).toEqual(['u3']);
    panel.search.set('4098');
    expect(panel.visible().map(student => student.userId)).toEqual(['u2']);
    expect(panel.selectedCount()).toBe(1);
  });

  it('sends "select all" as a list of the selected students', async () => {
    await render();
    panel.toggleAll(true);
    fill();
    panel.submit();
    expect(drafts[0].recipients).toEqual({ target: 'SELECTED', studentIds: ['u1', 'u2', 'u3'] });
    expect([drafts[0].mode, drafts[0].amount, drafts[0].concept.code, drafts[0].reason]).toEqual([
      'credit',
      50,
      'CLASS_PARTICIPATION',
      undefined,
    ]);
  });

  it('hides "select all" while a search is on, keeping the selection', async () => {
    await render();
    panel.toggleAll(true);
    panel.search.set('Gómez');
    fixture.detectChanges();
    expect(host().querySelector('.list li.select-all')).toBeNull();
    expect(host().querySelectorAll('.list li').length).toBe(1);
    expect(panel.selectedCount()).toBe(3);
    panel.toggle('u2', false);
    expect(panel.allSelected()).toBe(false);
  });

  it('unchecks everybody with "select all"', async () => {
    await render();
    panel.toggleAll(true);
    panel.toggleAll(false);
    expect(panel.selectedCount()).toBe(0);
  });

  it('opens with the student it was asked for already picked', async () => {
    await render(POLICY, ['u2']);
    fill();
    panel.submit();
    expect(drafts[0].recipients).toEqual({ target: 'SINGLE', studentIds: ['u2'] });
  });

  it('shows only the locked student, without a search or checkboxes, and sends to them', async () => {
    await render(POLICY, ['u2']);
    fixture.componentRef.setInput('students', [STUDENTS[1]]);
    fixture.componentRef.setInput('locked', true);
    fixture.detectChanges();
    expect(host().querySelector('generic-search-field')).toBeNull();
    expect(host().querySelector('generic-checkbox')).toBeNull();
    expect(host().querySelector('.locked-student')?.textContent).toContain('Gómez, Luis');
    expect(host().textContent).not.toContain('Pérez, Ana');
    fill();
    panel.submit();
    expect(drafts[0].recipients).toEqual({ target: 'SINGLE', studentIds: ['u2'] });
  });

  it('never sends to a locked student with no active account, and says why', async () => {
    await render(POLICY, ['u9']);
    fixture.componentRef.setInput('students', []);
    fixture.componentRef.setInput('locked', true);
    fixture.detectChanges();
    fill();
    fixture.detectChanges();
    expect(host().textContent).toContain('accounting.coinAdjustment.students.lockedEmpty');
    expect(host().textContent).not.toContain('accounting.coinAdjustment.missing.students');
    expect(panel.selectedCount()).toBe(0);
    expect(panel.canSubmit()).toBe(false);
    panel.submit();
    expect(drafts).toEqual([]);
  });

  it('does not send while the list of the course is still loading', async () => {
    await render(POLICY, ['u2']);
    fixture.componentRef.setInput('rosterLoading', true);
    fill();
    fixture.detectChanges();
    expect(panel.canSubmit()).toBe(false);
    fixture.componentRef.setInput('rosterLoading', false);
    fixture.detectChanges();
    expect(panel.canSubmit()).toBe(true);
  });

  it('lists everything still missing right above the send button', async () => {
    await render();
    const missing = (): string[] =>
      Array.from(host().querySelectorAll('.missing-list li')).map(
        li => li.textContent?.trim() ?? '',
      );
    expect(missing()).toEqual([
      'accounting.coinAdjustment.missing.concept',
      'accounting.coinAdjustment.missing.amount',
      'accounting.coinAdjustment.missing.students',
    ]);
    expect(host().querySelector('.missing + .actions')).not.toBeNull();
    // The send button points at the list, so a screen reader hears why it is off.
    expect(host().querySelector('.missing')?.id).toBe('coin-adjustment-missing');
    expect(
      host().querySelector('.actions [aria-describedby="coin-adjustment-missing"]'),
    ).not.toBeNull();

    fill();
    panel.toggle('u1', true);
    fixture.detectChanges();
    expect(missing()).toEqual([]);
    expect(host().querySelector('.missing')).toBeNull();
    expect(panel.canSubmit()).toBe(true);
  });

  it('keeps the preselected student while the list of the course loads', async () => {
    await TestBed.configureTestingModule({
      imports: [CoinAdjustmentPanelComponent],
      providers: [provideFakeI18n()],
    }).compileComponents();
    fixture = TestBed.createComponent(CoinAdjustmentPanelComponent);
    panel = fixture.componentInstance as unknown as PanelApi;
    fixture.componentRef.setInput('policy', POLICY);
    fixture.componentRef.setInput('students', []);
    fixture.componentRef.setInput('rosterLoading', true);
    fixture.componentRef.setInput('preselected', ['u2']);
    fixture.detectChanges();
    fixture.componentRef.setInput('students', STUDENTS);
    fixture.componentRef.setInput('rosterLoading', false);
    fixture.detectChanges();
    expect(panel.selectedCount()).toBe(1);
  });

  it('shows each tab its own reasons and empties the reason when the tab changes', async () => {
    await render();
    expect(panel.conceptOptions().map(option => option.value)).toEqual([
      'CLASS_PARTICIPATION',
      'OTHER',
    ]);
    panel.pickConcept('CLASS_PARTICIPATION');
    panel.pickMode('debit');
    expect(panel.conceptCode()).toBe('');
    expect(panel.conceptOptions().map(option => option.value)).toEqual([
      'CREDIT_CORRECTION',
      'OTHER',
    ]);
  });

  it('asks for the description only with "Otro motivo", and then sends it', async () => {
    await render();
    panel.toggle('u1', true);
    fill('10', 'OTHER');
    expect(panel.needsDescription()).toBe(true);
    expect(panel.canSubmit()).toBe(false);
    panel.description.set('  Premio especial  ');
    expect(panel.canSubmit()).toBe(true);
    panel.submit();
    expect(drafts[0].reason).toBe('Premio especial');
  });

  it('hides the debit tab when the policy turns it off', async () => {
    await render({ ...POLICY, debitEnabled: false });
    expect(panel.tabs().map(tab => tab.id)).toEqual(['credit']);
    expect(host().querySelector('generic-tabs')).toBeNull();
  });

  it('checks the amount per student against the cap of the policy', async () => {
    await render();
    panel.toggleAll(true);
    fill('100');
    expect(panel.canSubmit()).toBe(true);
    fill('101');
    expect(panel.amountError()).toBe('accounting.coinAdjustment.amount.errors.tooLarge');
    expect(panel.canSubmit()).toBe(false);
    fill('1,5');
    expect(panel.amountError()).toBe('accounting.coinAdjustment.amount.errors.format');
  });

  it('blocks a selection the policy does not allow', async () => {
    await render({ ...POLICY, allowedTargets: ['SINGLE'], maxStudents: 2 });
    fill();
    panel.toggle('u1', true);
    expect(panel.canSubmit()).toBe(true);
    panel.toggle('u2', true);
    expect(panel.studentsError()).toBe('accounting.coinAdjustment.students.selectedNotAllowed');
    expect(panel.canSubmit()).toBe(false);
  });

  it('lists the students the adjustment left out', async () => {
    await render();
    fixture.componentRef.setInput('skipped', [
      { id: 'u2', name: 'Gómez, Luis', reasonKey: 'accounting.coinAdjustment.skipped.reason.x' },
    ]);
    fixture.detectChanges();
    expect(host().querySelector('.skipped')?.textContent).toContain('Gómez, Luis');
  });

  it('keeps who was left out folded under the arrow until it is opened', async () => {
    await render();
    fixture.componentRef.setInput('skipped', [
      { id: 'u2', name: 'Gómez, Luis', reasonKey: 'accounting.coinAdjustment.skipped.reason.x' },
    ]);
    fixture.detectChanges();
    const list = (): HTMLElement => host().querySelector<HTMLElement>('.skipped')!;
    const arrow = host().querySelector<HTMLButtonElement>('.skipped-toggle')!;
    expect(list().hidden).toBe(true);
    expect(arrow.getAttribute('aria-expanded')).toBe('false');
    expect(arrow.getAttribute('aria-controls')).toBe(list().id);

    arrow.click();
    fixture.detectChanges();
    expect(list().hidden).toBe(false);
    expect(arrow.getAttribute('aria-expanded')).toBe('true');
    expect(arrow.getAttribute('aria-label')).toBe('accounting.coinAdjustment.skipped.hide');

    // Another answer starts folded again.
    fixture.componentRef.setInput('skipped', [
      { id: 'u3', name: 'Ruiz, Ana', reasonKey: 'accounting.coinAdjustment.skipped.reason.x' },
    ]);
    fixture.detectChanges();
    expect(list().hidden).toBe(true);
  });

  it('keeps a refused movement on its own tab', async () => {
    await render();
    fixture.componentRef.setInput('failure', { kind: 'noEligible' });
    fixture.componentRef.setInput('skipped', [
      { id: 'u2', name: 'Gómez, Luis', reasonKey: 'accounting.coinAdjustment.skipped.reason.x' },
    ]);
    fixture.componentRef.setInput('resultMode', 'debit');
    fixture.componentInstance.mode.set('debit');
    fixture.detectChanges();
    const text = (): string => host().querySelector('.result')?.textContent ?? '';
    expect(text()).toContain('accounting.coinAdjustment.skipped.titleOne');
    expect(host().querySelector('.skipped-toggle')).not.toBeNull();

    fixture.componentInstance.mode.set('credit');
    fixture.detectChanges();
    expect(text()).not.toContain('accounting.coinAdjustment.skipped.titleOne');
    expect(host().querySelector('.skipped-toggle')).toBeNull();

    fixture.componentInstance.mode.set('debit');
    fixture.detectChanges();
    expect(text()).toContain('accounting.coinAdjustment.skipped.titleOne');
  });

  it('never says "nobody could get it": the list of who and why says it', async () => {
    await render();
    fixture.componentRef.setInput('failure', { kind: 'noEligible' });
    fixture.componentRef.setInput('skipped', [
      { id: 'u2', name: 'Gómez, Luis', reasonKey: 'accounting.coinAdjustment.skipped.reason.x' },
    ]);
    fixture.detectChanges();
    const text = host().querySelector('.result')?.textContent ?? '';
    expect(text).not.toContain('accounting.coinAdjustment.errors.noEligible');
    expect(text).toContain('accounting.coinAdjustment.skipped.titleOne');
  });

  it('keeps invalid amounts in the input and shows an inline error instead of reverting (R3)', async () => {
    await render();
    const input = host().querySelector<HTMLInputElement>(
      'generic-input input[inputmode="numeric"]',
    )!;
    const type = (value: string): void => {
      input.value = value;
      input.dispatchEvent(new Event('input'));
      fixture.detectChanges();
    };
    type('999');
    expect(panel.amountText()).toBe('999');
    expect(panel.amountError()).toBe('accounting.coinAdjustment.amount.errors.tooLarge');
    expect(panel.canSubmit()).toBe(false);

    type('-5');
    expect(panel.amountText()).toBe('-5');
    expect(panel.amountError()).toBe('accounting.coinAdjustment.amount.errors.positive');

    type('1.5');
    expect(panel.amountText()).toBe('1.5');
    expect(panel.amountError()).toBe('accounting.coinAdjustment.amount.errors.format');

    type('0');
    expect(panel.amountText()).toBe('0');
    expect(panel.amountError()).toBe('accounting.coinAdjustment.amount.errors.positive');

    type('100');
    expect(panel.amountText()).toBe('100');
    expect(panel.amountError()).toBe('');
  });

  it('blocks submit and shows an error when the description exceeds 100 characters (R1)', async () => {
    await render();
    panel.toggle('u1', true);
    fill('10', 'OTHER');
    panel.description.set('a'.repeat(101));
    fixture.detectChanges();

    expect(panel.descriptionError()).toBe('accounting.coinAdjustment.reason.descriptionTooLong');
    expect(panel.missingKeys()).toContain('accounting.coinAdjustment.missing.descriptionTooLong');
    expect(panel.canSubmit()).toBe(false);

    panel.submit();
    expect(drafts).toEqual([]);

    panel.description.set('a'.repeat(100));
    fixture.detectChanges();
    expect(panel.descriptionError()).toBe('');
    expect(panel.canSubmit()).toBe(true);
  });

  it('uses singular summary and skipped titles for one student (R2)', async () => {
    await render();
    panel.toggle('u1', true);
    fixture.detectChanges();
    expect(host().querySelector('.summary')?.textContent).toContain(
      'accounting.coinAdjustment.summary.selectedOne',
    );

    panel.toggle('u2', true);
    fixture.detectChanges();
    expect(host().querySelector('.summary')?.textContent).toContain(
      'accounting.coinAdjustment.summary.selected',
    );
    expect(host().querySelector('.summary')?.textContent).not.toContain(
      'accounting.coinAdjustment.summary.selectedOne',
    );
  });
});
