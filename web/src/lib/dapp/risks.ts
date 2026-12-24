// What needs a second yes, because it is how most wallets are emptied. A request can still be approved, but not by habit.
import type { Change, Permission } from '../chain/types'
import type { Permit } from './permits'

export type Risk = 'riskAll' | 'riskUnlimited' | 'riskOver' | 'riskFake' | 'riskNothing'
/** Some tokens keep the amount in fewer bits, so the largest number is not always the same. */
export const isUnlimited = (amount: bigint) => amount === 2n ** 96n - 1n || amount >= 2n ** 128n
type Given = { kind: Permission['kind'] | Permit['kind']; amount: bigint; balance: bigint }

/** `quiet` is for a call that changed nothing which could be measured. */
export function risksOf(permissions: Given[], changes: Pick<Change, 'amount' | 'info'>[] = [], quiet = false): Risk[] {
  const amounts = permissions.filter((p) => p.kind !== 'all' && p.kind !== 'nft')
  const found: [Risk, boolean][] = [
    ['riskAll', permissions.some((p) => p.kind === 'all')],
    ['riskUnlimited', amounts.some((p) => isUnlimited(p.amount))],
    ['riskOver', amounts.some((p) => !isUnlimited(p.amount) && p.amount > p.balance)],
    ['riskFake', changes.some((c) => c.amount > 0n && c.info.problem === 'impostor')],
    ['riskNothing', quiet],
  ]
  return found.filter(([, is]) => is).map(([risk]) => risk)
}
