// How a transfer is explained before it is signed. The send screen and the requests of apps use the same words.
import { showCents, showExact, toCents } from '../amount'
import { amountOf, app } from '../app.svelte'
import { kindOf } from '../chain'
import type { Network } from '../chain/networks'
import { type Holding, type Prepared, TransferError } from '../chain/types'
import { dollars, settings, t } from '../settings.svelte'

/** What stands in the way of a transfer, and which field it belongs to. */
export type Problem = { field?: 'to' | 'amount'; text: string; gas?: boolean }

/** Everything here comes from the bytes that will be signed, not from what was asked for. */
export function describeTransfer({ transfer: x, maxFee }: Prepared, holding: Holding, native: Holding) {
  const [s, symbol] = [settings.separators, native.symbol]
  const isNative = x.asset === 'native'
  const cents = holding.price ? toCents(x.amount, holding.decimals, holding.price) : null
  const feeCents = native.price ? toCents(maxFee, native.decimals, native.price) : null
  const own = app.ownAccount(x.to)
  return {
    to: x.to, memo: x.memo, amount: `${showExact(x.amount, holding.decimals, s)}`, value: cents !== null && !holding.network.testnet ? showCents(cents, s) : null,
    fee: `${showExact(maxFee, native.decimals, s)} ${symbol}`, feeValue: feeCents && !holding.network.testnet ? dollars(showCents(feeCents, s)) : '',
    total: isNative ? `${showExact(x.amount + maxFee, native.decimals, s)} ${symbol}` : `${showExact(x.amount, holding.decimals, s)} ${holding.symbol}`,
    relation: own ? t('ownRecipient', { name: own }) : app.hasSentTo(x.to) ? t('knownRecipient') : t('newRecipient'), familiar: !!own || app.hasSentTo(x.to),
    // The second test needs no price, because a dishonest server could hide it.
    high: (cents !== null && feeCents !== null && feeCents > 100n && feeCents * 10n > cents) || maxFee * 10n >= native.balance,
  }
}
export type TransferView = ReturnType<typeof describeTransfer>

/** The most that a call can cost, apart from what it moves. */
export function describeFee(maxFee: bigint, native: Holding) {
  const cents = native.price ? toCents(maxFee, native.decimals, native.price) : null
  return { fee: `${showExact(maxFee, native.decimals, settings.separators)} ${native.symbol}`, feeValue: cents && !native.network.testnet ? dollars(showCents(cents, settings.separators)) : '', high: maxFee * 10n >= native.balance }
}

/** Why a call of a contract cannot be approved. */
export function callProblem(e: unknown, network: Network): string {
  const values = { network: network.name, symbol: network.native.symbol }
  const problem = e instanceof TransferError ? e.problem : null
  const texts = { rejected: 'callRejected', untried: 'callUntried', differs: 'callDiffers', 'no-contract': 'callNoContract', stranger: 'callStranger', unclear: 'callUnclear', balance: 'callOver', gas: 'gasNone' } as const
  return t(problem && problem in texts ? texts[problem as keyof typeof texts] : 'prepareFailed', values)
}

/** Why a transfer could not be prepared. */
export function transferProblem(e: unknown, h: Holding): Problem {
  const values = { network: h.network.name, symbol: h.network.native.symbol, amount: amountOf(h) }
  const problem = e instanceof TransferError ? e.problem : null
  if (problem === 'gas') return { field: 'amount', text: t('gasNone', values), gas: true }
  if (problem === 'self' || problem === 'contract' || problem === 'invalid') return { field: 'to', text: t(problem === 'self' ? 'selfTransfer' : problem === 'contract' ? 'contractRecipient' : 'invalidRecipient', values) }
  if (problem === 'busy') return { text: t('sendBusy') }
  if (problem === 'waiting') return { field: 'amount', text: t('waitingCoins', { ...values, n: kindOf(h.network).speeds!.normal }) }
  if (problem === 'min-new' || problem === 'min-left' || problem === 'min-send') return { field: 'amount', text: t(problem === 'min-new' ? 'minNew' : problem === 'min-left' ? 'minLeft' : 'minSend', { ...values, amount: showExact((e as TransferError).least, h.network.native.decimals, settings.separators) }) }
  if (problem === 'reserve') return { field: 'amount', text: t('reserve', { ...values, amount: showExact((e as TransferError).least, h.network.native.decimals, settings.separators) }) }
  if (problem === 'tag') return { text: t('tagNeeded') }
  if (problem === 'refusal') return { field: 'to', text: t('refusal', { symbol: h.symbol }) }
  if (problem === 'token-contract') return { field: 'to', text: t('tokenContract') }
  if (problem === 'balance') return { field: 'amount', text: t('amountOver', { ...values, symbol: h.symbol }) }
  if (problem === 'amount') return { field: 'amount', text: t('amountZero') }
  if (problem === 'frozen') return { text: t('frozen', { symbol: h.symbol }) }
  return { text: t(problem === 'rejected' ? 'rejected' : 'prepareFailed', values) }
}
