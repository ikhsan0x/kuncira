// The script that Kuncira's browser on Android gives to a page, android/app/src/main/assets/provider.js, in a page that is only pretended.
import { readFileSync } from 'node:fs'
import { runInNewContext } from 'node:vm'
import { describe, expect, it } from 'vitest'
import { LOGO } from '../src/lib/ui/logo.ts'

const script = readFileSync(new URL('../../android/app/src/main/assets/provider.js', import.meta.url), 'utf8')
type Provider = { request(asked: unknown): Promise<unknown>; on(event: string, run: (data: unknown) => void): Provider; [key: string]: any }

function open({ inside = false, secure = true, taken }: { inside?: boolean; secure?: boolean; taken?: unknown } = {}) {
  const sent: { id: number; method: string; params?: unknown }[] = []
  const page = new EventTarget() as EventTarget & Record<string, any>
  const announced: any[] = []
  const bridge = { postMessage: (text: string) => sent.push(JSON.parse(text)), onmessage: null as null | ((e: { data: string }) => void) }
  Object.assign(page, { kunciraBridge: bridge, isSecureContext: secure, crypto: globalThis.crypto, window: page, Event, CustomEvent, setTimeout, JSON, Object, Map, Promise, Error })
  page.top = inside ? {} : page
  if (taken) page.ethereum = taken
  page.addEventListener('eip6963:announceProvider', (e) => announced.push((e as CustomEvent).detail))
  // What a page finds as a name without `window` in front.
  runInNewContext(script, page)
  const say = (message: unknown) => bridge.onmessage!({ data: JSON.stringify(message) })
  return { page, sent, announced, say, answer: (result: unknown) => say({ id: sent.at(-1)!.id, result }), refuse: (error: unknown) => say({ id: sent.at(-1)!.id, error }), ethereum: page.ethereum as Provider }
}

describe('the wallet that a page sees', () => {
  it('passes requests on, and gives each its own answer', async () => {
    const { ethereum, sent, say, refuse } = open()
    const [first, second] = [ethereum.request({ method: 'eth_accounts' }), ethereum.request({ method: 'eth_getBalance', params: ['0x00', 'latest'] })]
    expect(sent.map(({ method, params }) => [method, params])).toEqual([['eth_accounts', undefined], ['eth_getBalance', ['0x00', 'latest']]])
    say({ id: sent[1]!.id, result: '0x5' })
    say({ id: sent[0]!.id, result: [] })
    expect(await first).toEqual([])
    expect(await second).toBe('0x5')
    const third = ethereum.request({ method: 'personal_sign' })
    refuse({ code: 4001, message: 'The user declined', data: '0x00' })
    await expect(third).rejects.toMatchObject({ code: 4001, message: 'The user declined', data: '0x00' })
    // A second answer, or one to nothing, changes nothing.
    say({ id: sent[0]!.id, result: ['0x1'] })
    say({ id: 99, error: { code: 1, message: '' } })
  })
  it('refuses what cannot be sent', async () => {
    const { ethereum, sent } = open()
    const loop: Record<string, unknown> = {}
    loop.self = loop
    for (const bad of [undefined, null, {}, { method: 5 }, { method: '' }]) await expect(ethereum.request(bad)).rejects.toMatchObject({ code: -32600 })
    for (const params of [loop, 'x'.repeat(300_001)]) await expect(ethereum.request({ method: 'a', params })).rejects.toMatchObject({ code: -32602 })
    expect(sent).toEqual([])
  })
  it('tells of changes', async () => {
    const { ethereum, say, answer } = open()
    const heard: unknown[] = []
    const run = (data: unknown) => heard.push(data)
    ethereum.on('accountsChanged', run).on('chainChanged', run)
    ethereum.once('accountsChanged', () => heard.push('once'))
    say({ event: 'accountsChanged', data: ['0x1'] })
    say({ event: 'chainChanged', data: '0x2105' })
    expect(ethereum.chainId).toBe('0x2105')
    ethereum.removeListener('accountsChanged', run)
    say({ event: 'accountsChanged', data: [] })
    expect(heard).toEqual([['0x1'], 'once', '0x2105'])
    const asked = ethereum.request({ method: 'eth_chainId' })
    answer('0x1')
    expect([await asked, ethereum.chainId]).toEqual(['0x1', '0x1'])
  })
  it('announces itself like other wallets do', () => {
    const { page, announced, ethereum } = open()
    page.dispatchEvent(new Event('eip6963:requestProvider'))
    expect(announced).toHaveLength(2)
    const { info, provider } = announced[0]
    expect(provider).toBe(ethereum)
    expect(info).toMatchObject({ name: 'Kuncira', rdns: 'space.kevincode.kuncira' })
    expect(info.uuid).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)
    const icon = decodeURIComponent(info.icon)
    expect(icon).toMatch(/^data:image\/svg\+xml,<svg /)
    expect(icon).toContain(LOGO.symbol)
    expect(Object.isFrozen(info)).toBe(true)
  })
  it('is only for the page itself, and leaves another wallet in its place', () => {
    expect(open({ inside: true })).toMatchObject({ ethereum: undefined, announced: [] })
    expect(open({ secure: false })).toMatchObject({ ethereum: undefined, announced: [] })
    const other = {}
    const { ethereum, announced } = open({ taken: other })
    expect(ethereum).toBe(other)
    expect(announced).toHaveLength(1)
  })
  it('still answers in the old ways', async () => {
    const { ethereum, sent, answer, refuse } = open()
    const enabled = ethereum.enable()
    answer(['0x1'])
    expect(await enabled).toEqual(['0x1'])
    const plain = ethereum.send('net_version', [])
    answer('1')
    expect([sent.at(-1)!.method, await plain]).toEqual(['net_version', '1'])
    const back = new Promise((done) => ethereum.sendAsync({ id: 7, method: 'eth_accounts' }, (error: unknown, said: unknown) => done([error, said])))
    answer([])
    expect(await back).toEqual([null, { id: 7, jsonrpc: '2.0', result: [] }])
    const failed = new Promise((done) => ethereum.send({ id: 8, method: 'a' }, (error: unknown) => done(error)))
    refuse({ code: 4200, message: 'No' })
    expect(await failed).toMatchObject({ code: 4200 })
  })
})
