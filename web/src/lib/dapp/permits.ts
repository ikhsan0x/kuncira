// Structured data that gives somebody permission to take tokens. It costs no fee and leaves no trace until it is used, which is why
// thieves like it. It is recognised by its exact definition, because only with that does a token accept the signature.
import type { Address } from 'viem'
import { PERMIT2, UNLIMITED } from '../chain/evm/simulate'
import { definition, type ReadTypedData } from '../chain/evm/typed-data'

export type Permit = {
  /** `once` is used up by the first transfer. The others stay until they are used up, over or taken back. */
  kind: 'token' | 'permit2' | 'once'
  token: Address; spender: Address; amount: bigint
  /** When the permission itself ends, in seconds. Missing when it does not. */
  until?: number
  /** Until when the signature can be handed in, in seconds. */
  usable: number
}
type Values = Record<string, unknown>
const DETAILS = 'PermitDetails(address token,uint160 amount,uint48 expiration,uint48 nonce)'
const TOKENS = 'TokenPermissions(address token,uint256 amount)'
const [ONCE, BATCH] = ['TransferFrom(TokenPermissions permitted,address spender,uint256 nonce,uint256 deadline', 'TransferFrom(TokenPermissions[] permitted,address spender,uint256 nonce,uint256 deadline']
/** A date that is so far away that it means never. */
const time = (v: unknown) => Number((v as bigint) > 8_640_000_000_000n ? 8_640_000_000_000n : (v as bigint))
const list = (v: unknown) => (Array.isArray(v) ? v : [v]) as Values[]

/** Null when the data is something else, and `foreign` when it is the permission of another account. */
export function readPermits({ data, chainId, contract }: ReadTypedData, owner: Address): { permits: Permit[]; more: boolean } | 'foreign' | null {
  if (chainId === undefined || !contract) return null
  const { primaryType, message: m } = data
  const type = definition(data, primaryType)
  if (type === 'Permit(address owner,address spender,uint256 value,uint256 nonce,uint256 deadline)') {
    if (m.owner !== owner) return 'foreign'
    return { more: false, permits: [{ kind: 'token', token: contract, spender: m.spender as Address, amount: m.value as bigint, usable: time(m.deadline) }] }
  }
  // The form of DAI: all or nothing, and a date of zero never ends.
  if (type === 'Permit(address holder,address spender,uint256 nonce,uint256 expiry,bool allowed)') {
    if (m.holder !== owner) return 'foreign'
    return { more: false, permits: [{ kind: 'token', token: contract, spender: m.spender as Address, amount: m.allowed ? UNLIMITED : 0n, usable: time((m.expiry as bigint) || UNLIMITED) }] }
  }
  if (contract !== PERMIT2) return null
  const spender = m.spender as Address
  if (type === `PermitSingle(PermitDetails details,address spender,uint256 sigDeadline)${DETAILS}` || type === `PermitBatch(PermitDetails[] details,address spender,uint256 sigDeadline)${DETAILS}`) {
    return { more: false, permits: list(m.details).map((d) => ({ kind: 'permit2', token: d.token as Address, spender, amount: d.amount as bigint, until: time(d.expiration), usable: time(m.sigDeadline) })) }
  }
  const plain = type === `Permit${ONCE})${TOKENS}` || type === `PermitBatch${BATCH})${TOKENS}`
  // The same with a part that only the app understands, for example an order.
  const extra = [`PermitWitness${ONCE},`, `PermitBatchWitness${BATCH},`].some((start) => type.startsWith(start)) && type.includes(TOKENS)
  if (!plain && !extra) return null
  return { more: extra, permits: list(m.permitted).map((p) => ({ kind: 'once', token: p.token as Address, spender, amount: p.amount as bigint, usable: time(m.deadline) })) }
}
