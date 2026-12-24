// How a permission to take tokens is told. The requests of apps and the list of permissions use the same words.
import { showExact } from '../amount'
import { shortAddress } from '../chain'
import type { AssetInfo, Permission } from '../chain/types'
import type { Permit } from '../dapp/permits'
import { isUnlimited } from '../dapp/risks'
import { settings, showDateTime, t } from '../settings.svelte'

type Info = Pick<AssetInfo, 'symbol' | 'decimals'> & { name?: string }
export type Given = Pick<Permission, 'asset' | 'spender' | 'amount' | 'id' | 'until'> & { kind: Permission['kind'] | Permit['kind']; info: Info; usable?: number }

export const labelOf = (info: Info, asset: string) => info.symbol || shortAddress(asset)
export const countOf = (amount: bigint, info: Info, asset: string) => `${showExact(amount, info.decimals ?? 0, settings.separators)} ${labelOf(info, asset)}`
export function whatOf({ kind, amount, id, info, asset }: Omit<Given, 'spender'>): string {
  const name = info.name || labelOf(info, asset)
  if (kind === 'all') return t('permAll', { name })
  if (kind === 'nft') return t('nftOf', { name, id: String(id ?? 0) })
  return isUnlimited(amount) ? t('permUnlimited', { symbol: labelOf(info, asset) }) : countOf(amount, info, asset)
}
/** Dates that nobody will live to see count as never. */
const CENTURY = 4_102_444_800
export function howLongOf({ kind, until, amount }: Pick<Given, 'kind' | 'until' | 'amount'>): string {
  if (kind === 'once') return t('permOnce')
  return until !== undefined && until < CENTURY ? t('permUntil', { date: showDateTime(until * 1000) }) : t(kind === 'all' || isUnlimited(amount) ? 'permStay' : 'permOpen')
}
export const usableOf = (usable: number) => (usable < CENTURY ? t('permUsable', { date: showDateTime(usable * 1000) }) : t('permUsableOpen'))
