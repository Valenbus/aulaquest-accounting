import type { RegionalFormatService } from '../../../core/format';
import type { I18nPort } from '../../../core/i18n';
import type { AccountingItem } from './accounting.models';

/**
 * Formats the time-to-live or expiration display text for an inventory item:
 * - not activated (`expiresAt == null`, `durationMinutes != null`): "Se activa al equiparlo · dura {{ n }} min" (pluralized 1 minuto / N minutos)
 * - activated (`expiresAt != null`): "Vence {{ date }}" in Buenos Aires time
 * - items with charges or non-TTL items: null
 */
export function formatItemTtl(
  item: Pick<AccountingItem, 'durationMinutes' | 'expiresAt'>,
  i18n: I18nPort,
  regionalFormat: RegionalFormatService,
): string | null {
  if (item.expiresAt != null) {
    const date = regionalFormat.dateTime(item.expiresAt);
    return i18n.t('accounting.inventory.ttlActivated', { date });
  }
  if (item.durationMinutes != null && item.expiresAt == null) {
    const n = item.durationMinutes;
    const key =
      n === 1
        ? 'accounting.inventory.ttlNotActivatedOne'
        : 'accounting.inventory.ttlNotActivatedMany';
    return i18n.t(key, { n });
  }
  return null;
}

/** Whether the item is a time-based (TTL) item that has not been equipped/activated yet. */
export function isNotActivatedTtl(
  item: Pick<AccountingItem, 'durationMinutes' | 'expiresAt'>,
): boolean {
  return item.durationMinutes != null && item.expiresAt == null;
}
