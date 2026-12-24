// The tests that visitors of the website can run in their own browser. This is the wallet's real code from the vault: it turns
// published test phrases into addresses and signatures, and compares them with what the official libraries gave.
// It runs in a Web Worker, never asks for anything, and contacts no server. docs/live-test.md explains how to rebuild the file.
import { entropyToMnemonic, mnemonicToSeedSync, validateMnemonic } from '@scure/bip39'
import { wordlist } from '@scure/bip39/wordlists/english.js'
import { hexToBytes, toHex } from 'viem'
import accounts from '../../shared/test-vectors/accounts.json'
import phrases from '../../shared/test-vectors/bip39.json'
import { accounts as bitcoinAccounts, plans as bitcoinPlans } from '../../shared/test-vectors/bitcoin.json'
import { accounts as dogecoinAccounts, plans as dogecoinPlans } from '../../shared/test-vectors/dogecoin.json'
import { accounts as litecoinAccounts, plans as litecoinPlans } from '../../shared/test-vectors/litecoin.json'
import { accounts as solanaAccounts, vectors as solanaTransfers } from '../../shared/test-vectors/solana.json'
import { accounts as suiAccounts, refused as suiRefused, transactions as suiTransfers } from '../../shared/test-vectors/sui.json'
import { accounts as tonAccounts, orders as tonOrders } from '../../shared/test-vectors/ton.json'
import { refused as evmRefused, vectors as evmTransfers } from '../../shared/test-vectors/transactions.json'
import { accounts as tronAccounts, vectors as tronTransfers } from '../../shared/test-vectors/tron.json'
import { accounts as xrpAccounts, refused as xrpRefused, transactions as xrpPayments } from '../../shared/test-vectors/xrp.json'
import type { Family } from './lib/chain/networks'
import { SIGNERS } from './lib/vault/signers'

export type Group = 'phrase' | 'evm' | 'tron' | 'solana' | 'bitcoin' | 'litecoin' | 'dogecoin' | 'xrp' | 'sui' | 'ton'
/** `expected` comes from the test data. `run` gives what this wallet makes of it, or throws. */
export type Check = { group: Group; kind: 'phrase' | 'address' | 'signature' | 'refusal'; name: string; expected: string; run: () => string | Promise<string> }
export type Result = { group: Group; kind: Check['kind']; name: string; ok: boolean; expected: string; found: string }

/** The phrase that every developer knows. It holds nothing, and the app refuses to import it. */
const WALLET = 'test test test test test test test test test test test junk'
const REFUSED = 'refused'

const seeds = new Map<string, Uint8Array>()
/** Making a seed takes 2048 rounds of hashing, so each one is made only once. */
const seedOf = (phrase: string) => { let seed = seeds.get(phrase); if (!seed) seeds.set(phrase, (seed = mnemonicToSeedSync(phrase))); return seed }

type Account = { index: number; address?: string; publicKey?: string }
const addresses = (group: Group, list: { family?: string; mnemonic: string; accounts: Account[] }[]): Check[] => list.flatMap(({ family = group, mnemonic, accounts }) => accounts.map((a): Check => ({
  group, kind: 'address', name: `${family} ${a.index}`, expected: a.address ?? a.publicKey!, run: () => SIGNERS[family as Family].addresses(seedOf(mnemonic), a.index + 1)[a.index]!,
})))
const signature = (group: Family & Group, name: string, unsigned: string, expected: string): Check => ({ group, kind: 'signature', name, expected, run: () => SIGNERS[group].sign(seedOf(WALLET), 0, unsigned) })
/** Something the wallet must not sign. */
const refusal = (group: Family & Group, name: string, account: number, unsigned: string): Check => ({ group, kind: 'refusal', name, expected: REFUSED, run: () => SIGNERS[group].sign(seedOf(WALLET), account, unsigned).then(() => 'signed', () => REFUSED) })
const plain = (hex: string) => hex.slice(2)
/** TRON wraps the signed bytes and the signature into two fields. */
const tronSigned = (unsigned: string, signed: string) => { const n = plain(unsigned).length / 2; return `0x0a${(n < 128 ? [n] : [(n & 127) | 128, n >> 7]).map((b) => b.toString(16).padStart(2, '0')).join('')}${plain(unsigned)}1241${plain(signed)}` }

export const checks = (): Check[] => [
  ...phrases.vectors.map((v): Check => ({ group: 'phrase', kind: 'phrase', name: `${v.mnemonic.split(' ').length} words`, expected: `${v.mnemonic} 0x${v.seed}`, run: () => `${entropyToMnemonic(hexToBytes(`0x${v.entropy}`), wordlist)} ${toHex(mnemonicToSeedSync(v.mnemonic, phrases.passphrase))}` })),
  ...phrases.invalid.map((v): Check => ({ group: 'phrase', kind: 'refusal', name: v.reason, expected: REFUSED, run: () => (validateMnemonic(v.mnemonic, wordlist) ? 'accepted' : REFUSED) })),

  ...addresses('evm', accounts.vectors), ...evmTransfers.map((v) => signature('evm', v.name, v.unsigned, v.signed)), ...evmRefused.map((v) => refusal('evm', v.name, 0, v.unsigned)),
  ...addresses('tron', tronAccounts), ...tronTransfers.map((v) => signature('tron', v.name, v.unsigned, tronSigned(v.unsigned, v.signature))), refusal('tron', 'another account', 1, tronTransfers[0]!.unsigned),
  ...addresses('solana', solanaAccounts), ...solanaTransfers.map((v) => signature('solana', v.name, v.unsigned, v.signed)), refusal('solana', 'another account', 1, solanaTransfers[0]!.unsigned),
  ...addresses('bitcoin', bitcoinAccounts), ...bitcoinPlans.map((v) => signature('bitcoin', v.name, v.unsigned, v.signed)), refusal('bitcoin', 'another account', 1, bitcoinPlans[0]!.unsigned),
  ...addresses('litecoin', litecoinAccounts), ...litecoinPlans.map((v) => signature('litecoin', v.name, v.unsigned, v.signed)), refusal('litecoin', 'another account', 1, litecoinPlans[0]!.unsigned),
  ...addresses('dogecoin', dogecoinAccounts), ...dogecoinPlans.map((v) => signature('dogecoin', v.name, v.unsigned, v.signed)), refusal('dogecoin', 'another account', 1, dogecoinPlans[0]!.unsigned),
  ...addresses('xrp', xrpAccounts), ...xrpPayments.map((v) => signature('xrp', v.name, v.unsigned, v.signed)), ...xrpRefused.map((v) => refusal('xrp', v.name, 0, v.unsigned)),
  ...addresses('sui', suiAccounts), ...suiTransfers.map((v) => signature('sui', v.name, v.unsigned, `${v.unsigned}.${v.signature}`)), ...suiRefused.map((v) => refusal('sui', v.name, 0, v.unsigned)),
  // After the transaction and a colon comes the public key, which only the app's own check needs.
  ...addresses('ton', tonAccounts), ...tonOrders.map((v) => ({ ...signature('ton', v.name, v.unsigned, v.signed), run: async () => (await SIGNERS.ton.sign(seedOf(WALLET), 0, v.unsigned)).split(':')[0]! })), refusal('ton', 'another account', 1, tonOrders[0]!.unsigned),
]

/** Runs the checks one after the other. An error counts as a wrong answer, never as a skipped one. */
export async function run(report: (result: Result) => void, list = checks()): Promise<{ passed: number; total: number }> {
  let passed = 0
  for (const { run, ...check } of list) {
    let found: string
    try { found = await run() } catch (e) { found = `error: ${(e as Error).message}` }
    const ok = found === check.expected
    if (ok) passed++
    report({ ...check, ok, found })
  }
  return { passed, total: list.length }
}
