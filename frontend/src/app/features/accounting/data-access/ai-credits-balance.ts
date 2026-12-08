import type { StudentCreditSummary } from '../../../shared/ai-credits/data-access/ai-credit.models';
import { isCreditDecimal } from '../../../shared/ai-credits/data-access/credit-economy-presentation';

/**
 * Credits the student can use now, as LLM reports them (exact decimal text), or null when the
 * wallet must not show them. Accounting never keeps nor calculates credits: it shows the V1
 * `balance.available.credits` of `GET /llm/me/ai-consumption`, the same figure "Mis créditos de
 * IA" shows. Never the V2 `balance.usable`: in a MANAGED course it reads the real economy, without
 * the cosmetic discount of the demo, and would show more credits than that screen (tpi-llm#531).
 * @param summary the V1 summary LLM answered, if any
 * @returns the figure to show, or null to leave the credits out
 */
export function aiCreditsAvailable(summary: StudentCreditSummary | undefined): string | null {
  const available = summary?.balance?.available?.credits;
  return isCreditDecimal(available) ? available : null;
}
