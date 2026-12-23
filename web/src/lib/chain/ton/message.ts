// The messages that this wallet sends: transfers of TON and of tokens ("jettons"), signed for the common wallet contract, version 4 revision 2.
import { ed25519 } from '@noble/curves/ed25519.js'
import { base64 } from '@scure/base'
import { bytesToHex, type Hex, hexToBytes } from 'viem'
import { same } from '../bytes'
import type { Address, Transfer } from '../types'
import { accountOf, type TonNet } from './address'
import { Cell, cell, fromBag, hexBag, Reader, toBag } from './cell'

/** The contract of the wallet, which every new account brings along with its first transfer. */
const CODE = fromBag(base64.decode('te6cckECFAEAAtQAART/APSkE/S88sgLAQIBIAIPAgFIAwYC5tAB0NMDIXGwkl8E4CLXScEgkl8E4ALTHyGCEHBsdWe9IoIQZHN0cr2wkl8F4AP6QDAg+kQByMoHy//J0O1E0IEBQNch9AQwXIEBCPQKb6Exs5JfB+AF0z/IJYIQcGx1Z7qSODDjDQOCEGRzdHK6kl8G4w0EBQB4AfoA9AQw+CdvIjBQCqEhvvLgUIIQcGx1Z4MesXCAGFAEywUmzxZY+gIZ9ADLaRfLH1Jgyz8gyYBA+wAGAIpQBIEBCPRZMO1E0IEBQNcgyAHPFvQAye1UAXKwjiOCEGRzdHKDHrFwgBhQBcsFUAPPFiP6AhPLassfyz/JgED7AJJfA+ICASAHDgIBIAgNAgFYCQoAPbKd+1E0IEBQNch9AQwAsjKB8v/ydABgQEI9ApvoTGACASALDAAZrc52omhAIGuQ64X/wAAZrx32omhAEGuQ64WPwAARuMl+1E0NcLH4AFm9JCtvaiaECAoGuQ+gIYRw1AgIR6STfSmRDOaQPp/5g3gSgBt4EBSJhxWfMYQE+PKDCNcYINMf0x/THwL4I7vyZO1E0NMf0x/T//QE0VFDuvKhUVG68qIF+QFUEGT5EPKj+AAkpMjLH1JAyx9SMMv/UhD0AMntVPgPAdMHIcAAn2xRkyDXSpbTB9QC+wDoMOAhwAHjACHAAuMAAcADkTDjDQOkyMsfEssfy/8QERITAG7SB/oA1NQi+QAFyMoHFcv/ydB3dIAYyMsFywIizxZQBfoCFMtrEszMyXP7AMhAFIEBCPRR8qcCAHCBAQjXGPoA0z/IVCBHgQEI9FHyp4IQbm90ZXB0gBjIywXLAlAGzxZQBPoCFMtqEssfyz/Jc/sAAgBsgQEI1xj6ANM/MFIkgQEI9Fnyp4IQZHN0cnB0gBjIywXLAlAFzxZQA/oCE8tqyx8Syz/Jc/sAAAr0AMntVAj45Sg='))
/** TON that goes along with a token, to pay for the way. What is left comes back. */
export const ATTACHED = 50_000_000n
/** The least that makes the recipient's wallet hear about a token, with its memo. */
const NOTICE = 1n
/** So that a memo fits into one cell. */
export const MEMO_BYTES = 120
export const OP = { transfer: 0x0f8a7ea5, arrive: 0x178d4519, notice: 0x7362d09c, rest: 0xd53276db } as const

const hex = (bytes: Uint8Array) => bytesToHex(bytes).slice(2)

/** What a contract is made of decides its address. */
const contract = (code: Cell, data: Cell) => cell().bits('00110').ref(code).ref(data).end()
const firstState = (net: TonNet, key: Uint8Array) => contract(CODE, cell().uint(0, 32).uint(net.walletId, 32).bytes(key).bits('0').end())
export const accountOfKey = (net: TonNet, key: Uint8Array) => `0:${hex(firstState(net, key).hash)}`

/**
 * How the accounts of one token are made: the order of their data, and the hash and depth of their code. With it, this device finds
 * the token account of any owner by itself, so a server cannot point to another one.
 */
const LAYOUTS = ['classic', 'status'] as const
export function tokenAccount(owner: string, master: string, program: string): string {
  const [, layout, hash, depth] = /^(classic|status):([0-9a-f]{64}):(\d{1,3})$/.exec(program) ?? []
  if (!layout) throw new Error('Unknown token program')
  const code = new Cell('', [], false, { hash: hexToBytes(`0x${hash}`), depth: Number(depth) })
  const data = cell().bits(layout === 'status' ? '0000' : '').coins(0n).address(owner).address(master)
  return `0:${hex(contract(code, layout === 'classic' ? data.ref(code).end() : data.end()).hash)}`
}
/** Finds the program that gives the same account as the token's own answer. Other kinds of tokens are not supported. */
export const findProgram = (master: string, code: Cell, owner: string, account: string) => LAYOUTS.map((l) => `${l}:${hex(code.hash)}:${code.depth}`).find((p) => tokenAccount(owner, master, p) === account)
export const codeOf = (program: string) => program.split(':')[1]!
/** Reads the balance from the data of a token account. Null when the data belongs to something else. */
export function tokenBalance(data: Cell, program: string, owner: string, master: string): bigint | null {
  const r = new Reader(data)
  if (program.startsWith('status')) r.bits(4)
  const balance = r.coins()
  return r.address() === owner && r.address() === master ? balance : null
}
export const seqnoOf = (data: Cell) => new Reader(data).num(32)

export const comment = (text: string) => cell().uint(0, 32).bytes(new TextEncoder().encode(text)).end()
function readComment(c: Cell): string {
  const r = new Reader(c)
  if (r.uint(32) !== 0n || r.left % 8 || !r.left || c.refs.length) throw new Error('Unsupported message')
  return new TextDecoder('utf-8', { fatal: true, ignoreBOM: true }).decode(r.bytes(r.left / 8))
}

export type Order = { transfer: Transfer; bounce: boolean; seqno: number; until: number; program?: string }
/** The part that the wallet signs. Its contract refuses it after `until`, or when `seqno` was used before. */
function request(net: TonNet, owner: string, { transfer: { to, asset, amount, memo }, bounce, seqno, until, program }: Order): Cell {
  const target = accountOf(to)
  const note = memo ? comment(memo) : null
  const message = (account: string, bounce: boolean, value: bigint, body: Cell | null) =>
    cell().bits(bounce ? '0110' : '0100').address(null).address(account).coins(value).bits('0').coins(0n).coins(0n).uint(0, 64).uint(0, 32).bits('0').maybe(body).end()
  const inner = asset === 'native' ? message(target, bounce, amount, note) : message(tokenAccount(owner, accountOf(asset), program ?? ''), true, ATTACHED,
    cell().uint(OP.transfer, 32).uint(until, 32).uint(seqno, 32).coins(amount).address(target).address(owner).bits('0').coins(NOTICE).maybe(note).end())
  return cell().uint(net.walletId, 32).uint(until, 32).uint(seqno, 32).uint(0, 8).uint(3, 8).ref(inner).end()
}

/** The message, and what cannot be read from it: who sends it, the form of the recipient's address, and which token the token account belongs to. */
type Plan = { from: string; to: Address; token: { address: Address; program: string } | null; message: string }
export function encodeOrder(net: TonNet, owner: string, order: Order): string {
  const { transfer: { to, asset }, program } = order
  const plan: Plan = { from: owner, to, token: asset === 'native' ? null : { address: asset, program: program ?? '' }, message: hex(toBag(request(net, owner, order))) }
  return JSON.stringify(plan)
}
/** Accepts only messages that this wallet makes itself. What the plan claims about the recipient and the token is computed again and compared. */
export function decodeOrder(net: TonNet, owner: string, text: string): Order & { body: Cell } {
  const { from, to, token, message } = JSON.parse(text) as Plan
  if (from !== owner) throw new Error('Another account')
  const body = hexBag(message)
  const outer = new Reader(body)
  outer.uint(32)
  const [until, seqno] = [outer.num(32), outer.num(32)]
  outer.uint(16)
  const inner = new Reader(outer.ref())
  inner.bits(2)
  const bounce = inner.flag()
  inner.bits(3)
  inner.address()
  let amount = inner.coins()
  inner.bits(1 + 4 + 4 + 64 + 32 + 1)
  let note = inner.maybe()
  if (token) {
    const r = new Reader(note ?? cell().end())
    r.uint(96)
    amount = r.coins()
    r.address(); r.address(); r.bits(1); r.coins()
    note = r.maybe()
  }
  const order: Order = { transfer: { to, asset: token?.address ?? 'native', amount, ...(note ? { memo: readComment(note) } : {}) }, bounce, seqno, until, ...(token ? { program: token.program } : {}) }
  if (amount <= 0n || encodeOrder(net, owner, order) !== text) throw new Error('Unsupported transaction')
  return { ...order, body }
}

const external = (account: string, body: Cell, state: Cell | null) => { const c = cell().bits('1000').address(account).coins(0n); return (state ? c.bits('11').ref(state) : c.bits('0')).bits('1').ref(body).end() }
/** The ID of a transfer, which explorers understand too. It leaves out the contract that the first transfer brings along. */
export const orderId = (account: string, body: Cell) => hex(external(account, body, null).hash)

/** The signed message for the network, and the public key to check it with. */
export function signOrder(net: TonNet, owner: string, text: string, secret: Uint8Array): string {
  const { body, seqno } = decodeOrder(net, owner, text)
  const key = ed25519.getPublicKey(secret)
  if (accountOfKey(net, key) !== owner) throw new Error('Another account')
  const signed = cell().bytes(ed25519.sign(body.hash, secret)).cell(body).end()
  return `${base64.encode(toBag(external(owner, signed, seqno === 0 ? firstState(net, key) : null)))}:${hex(key)}`
}
export function verifySigned(net: TonNet, owner: string, text: string, signed: string): string {
  const [bag, keyText] = signed.split(':') as [string, string]
  const { body, seqno } = decodeOrder(net, owner, text)
  const key = hexToBytes(`0x${keyText}` as Hex)
  if (accountOfKey(net, key) !== owner) throw new Error('Signed by the wrong account')
  const message = new Reader(fromBag(base64.decode(bag)).refs.at(-1)!)
  const signature = message.bytes(64)
  if (!same(message.rest().hash, body.hash)) throw new Error('The signed transaction differs')
  if (!ed25519.verify(signature, body.hash, key)) throw new Error('Signed by the wrong account')
  const signedBody = cell().bytes(signature).cell(body).end()
  if (!same(fromBag(base64.decode(bag)).hash, external(owner, signedBody, seqno === 0 ? firstState(net, key) : null).hash)) throw new Error('The signed transaction differs')
  return orderId(owner, signedBody)
}
