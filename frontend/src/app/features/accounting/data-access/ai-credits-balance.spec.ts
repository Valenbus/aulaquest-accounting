import { describe, expect, it } from 'vitest';

import type { StudentCreditSummary } from '../../../shared/ai-credits/data-access/ai-credit.models';

import { aiCreditsAvailable } from './ai-credits-balance';

/** A V1 summary whose only meaningful figure is `available`. */
function summary(available = '37400'): StudentCreditSummary {
  return {
    balance: { available: { credits: available, exactCredits: `${available}.000` } },
  } as unknown as StudentCreditSummary;
}

describe('aiCreditsAvailable', () => {
  it('shows the V1 available, the figure of "Mis créditos de IA"', () => {
    expect(aiCreditsAvailable(summary())).toBe('37400');
    expect(aiCreditsAvailable(summary('20000.5'))).toBe('20000.5');
  });

  it('shows nothing while V1 has not answered or when it failed', () => {
    expect(aiCreditsAvailable(undefined)).toBeNull();
  });

  it('shows nothing when LLM sent no V1 figure it can trust', () => {
    expect(aiCreditsAvailable(summary('-'))).toBeNull();
    expect(aiCreditsAvailable({ balance: {} } as unknown as StudentCreditSummary)).toBeNull();
  });
});
