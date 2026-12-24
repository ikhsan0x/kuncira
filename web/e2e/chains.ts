// One local chain per network, with stand-ins for the contracts the wallet reads.
import { type ChildProcess, spawn } from 'node:child_process'
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'
import { dirname } from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from '@playwright/test'
import { concat, type Hex, keccak256, numberToHex, pad, stringToHex } from 'viem'
import { qrRows } from '../src/lib/ui/qr.ts'
import data from '../../shared/networks.json' with { type: 'json' }

export const PORT = 18500
export const portOf = (id: string) => PORT + data.networks.findIndex((n) => n.id === id)
export const PRICES: Record<string, number> = { 'ETH / USD': 3150, 'USDC / USD': 1, 'USDT / USD': 1, 'BNB / USD': 600, 'MATIC / USD': 0.5, 'TRX / USD': 0.28, 'SOL / USD': 200, 'BTC / USD': 100_000, 'LTC / USD': 80, 'DOGE / USD': 0.05, 'XRP / USD': 2, 'SUI / USD': 3, 'TON / USD': 2, 'AVAX / USD': 6, 'HYPE / USD': 60, 'XPL / USD': 0.02, 'MON / USD': 0.02 }
const code = (name: string) => readFileSync(new URL(`./fixtures/${name}.hex`, import.meta.url), 'utf8').trim() as Hex

export async function rpc<T = Hex>(id: string, method: string, params: unknown[] = []): Promise<T> {
  const res = await fetch(`http://127.0.0.1:${portOf(id)}`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ jsonrpc: '2.0', id: 1, method, params }) })
  const body = (await res.json()) as { result: T; error?: { message: string } }
  if (body.error) throw new Error(`${method}: ${body.error.message}`)
  return body.result
}
const word = (n: bigint | number) => numberToHex(n, { size: 32 })
const text = (s: string) => { const h = stringToHex(s); const bytes = (h.length - 2) / 2; return (pad(h, { dir: 'right', size: 32 }).slice(0, 64) + (bytes * 2).toString(16).padStart(2, '0')) as Hex }
const slotOf = (owner: Hex) => keccak256(concat([pad(owner, { size: 32 }), word(3)]))

export async function placeToken(id: string, address: string, symbol: string, name: string, decimals: number) {
  await rpc(id, 'anvil_setCode', [address, code('weth9')])
  await rpc(id, 'anvil_setStorageAt', [address, word(0), text(name)])
  await rpc(id, 'anvil_setStorageAt', [address, word(1), text(symbol)])
  await rpc(id, 'anvil_setStorageAt', [address, word(2), word(decimals)])
}
/** Puts one of the contracts from `fixtures` on a chain. */
export const placeContract = (id: string, address: string, name: 'shop' | 'trickster' | 'collection' | 'hybrid' | 'permit2') => rpc(id, 'anvil_setCode', [address, code(name)])
export const setNative = (id: string, owner: string, amount: bigint) => rpc(id, 'anvil_setBalance', [owner, numberToHex(amount)])
export const setToken = (id: string, token: string, owner: string, amount: bigint) => rpc(id, 'anvil_setStorageAt', [token, slotOf(owner as Hex), word(amount)])
export const tokenBalance = async (id: string, token: string, owner: string) => BigInt(await rpc(id, 'eth_getStorageAt', [token, slotOf(owner as Hex), 'latest']))
export const nativeBalance = async (id: string, owner: string) => BigInt(await rpc(id, 'eth_getBalance', [owner, 'latest']))

export const SCANNED = '0xD1220A0cf47c7B9Be7A2E6BA89F429762e7b9aDb'
export const CAMERA = fileURLToPath(new URL('../test-results/camera.mjpeg', import.meta.url))
/** A picture of a QR code for the fake camera. */
async function drawCameraPicture() {
  const rows = qrRows(`ethereum:${SCANNED}@8453`)
  const squares = rows.flatMap((row, y) => row.map((on, x) => (on ? `<rect x="${x}" y="${y}" width="1" height="1"/>` : ''))).join('')
  const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH })
  const page = await browser.newPage({ viewport: { width: 640, height: 480 } })
  await page.setContent(`<body style="margin:0;background:#cfd6d2;display:grid;place-items:center;height:100vh"><svg style="width:300px;padding:28px;background:#fff" viewBox="0 0 ${rows.length} ${rows.length}" shape-rendering="crispEdges">${squares}</svg>`)
  mkdirSync(dirname(CAMERA), { recursive: true })
  writeFileSync(CAMERA, await page.screenshot({ type: 'jpeg', quality: 92 }))
  await browser.close()
}

// returns (1, price, 0, now, 1)
const feed = (price: number) => `0x7f${word(Math.round(price * 1e8)).slice(2)}602052${'42606052'}${'6001600052'}${'6001608052'}60a06000f3` as Hex
// returns one number
const constant = (n: bigint) => `0x7f${word(n).slice(2)}60005260206000f3` as Hex

export default async function setup() {
  await drawCameraPicture()
  const require = createRequire(import.meta.url)
  const root = require.resolve('@foundry-rs/anvil/package.json')
  const binary = createRequire(root).resolve(`@foundry-rs/anvil-${process.platform}-${process.arch === 'x64' ? 'amd64' : 'arm64'}/bin/anvil${process.platform === 'win32' ? '.exe' : ''}`)
  const evm = data.networks.filter((n) => n.family === 'evm')
  const feeds = data.networks.flatMap((n) => [n.native.usdFeed, ...n.tokens.map((t) => t.usdFeed)].flatMap((f) => (f ? [{ at: (f as { network?: string }).network ?? n.id, ...f }] : [])))
  const running: ChildProcess[] = evm.map((n) => spawn(binary, ['--port', String(portOf(n.id)), '--chain-id', String(n.chainId), '--silent', '--accounts', '1'], { stdio: 'ignore' }))
  await Promise.all(evm.map(async (n) => {
    for (let i = 0; ; i++) { try { await rpc(n.id, 'eth_chainId'); break } catch (e) { if (i > 100) throw e; await new Promise((r) => setTimeout(r, 100)) } }
    await rpc(n.id, 'anvil_setCode', [data.multicall3, code('multicall3')])
    await rpc(n.id, 'evm_mine') // the first block has no useful timestamp
    if (n.l1FeeOracle) await rpc(n.id, 'anvil_setCode', [n.l1FeeOracle, constant(2_000_000_000n)])
    for (const t of n.tokens) await placeToken(n.id, t.address, t.symbol, t.name, t.decimals)
    for (const f of feeds) if (f.at === n.id) await rpc(n.id, 'anvil_setCode', [f.address, feed(PRICES[f.description]!)])
  }))
  return () => { for (const p of running) p.kill() }
}
