// TON test vectors: made with TON's own libraries, and verified with Trust Wallet Core.
import assert from 'node:assert/strict'
import { createPublicKey, verify as verifySignature } from 'node:crypto'
import { mnemonicToSeedSync } from '@scure/bip39'
import { Address, beginCell, Cell, contractAddress, external, internal, storeMessage, storeMessageRelaxed } from '@ton/core'
import { deriveEd25519Path, keyPairFromSeed, mnemonicValidate, sign } from '@ton/crypto'
import { WalletContractV4 } from '@ton/ton'
import { initWasm } from '@trustwallet/wallet-core'

const SPEC = 'abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about'
const NETS = [['ton', 698983191, false], ['ton-testnet', 698983188, true]]
const USDT = Address.parse('EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs')
const [ATTACHED, UNTIL] = [50_000_000n, 1_798_010_000]
const hex = (b) => Buffer.from(b).toString('hex')
const keyOf = async (mnemonic, account) => keyPairFromSeed(await deriveEd25519Path(Buffer.from(mnemonicToSeedSync(mnemonic)), [44, 607, account]))
const walletOf = (keys, walletId) => WalletContractV4.create({ workchain: 0, publicKey: keys.publicKey, walletId })
const text = (memo) => beginCell().storeUint(0, 32).storeStringTail(memo).endCell()
/** The code of a token account, which may only be a reference to the network's library. */
const CODES = {
  // Tether's token, whose accounts begin with a status.
  status: Cell.fromBase64('te6cckEBAQEAIwAIQgKPRS16Tf10BmtoI2UXclntBXNENb52tf1L1divK3w9aCBrv3Y='),
  classic: beginCell().storeUint(0xff00f4a413, 40).storeRef(beginCell().storeUint(7, 3).storeRef(beginCell().endCell()).endCell()).endCell(),
}
const programOf = (layout) => `${layout}:${hex(CODES[layout].hash())}:${CODES[layout].depth()}`
function boxOf(owner, master, layout) {
  const data = beginCell().storeUint(0, layout === 'status' ? 4 : 0).storeCoins(0).storeAddress(owner).storeAddress(master)
  return contractAddress(0, { code: CODES[layout], data: (layout === 'classic' ? data.storeRef(CODES.classic) : data).endCell() })
}

export async function generate(phrases) {
  const accounts = []
  for (const mnemonic of [SPEC, ...phrases]) for (const [family, walletId, testOnly] of NETS) {
    const list = []
    for (const index of [0, 1, 9]) { const wallet = walletOf(await keyOf(mnemonic, index), walletId); list.push({ index, path: `m/44'/607'/${index}'`, address: wallet.address.toString({ bounceable: false, testOnly }), account: wallet.address.toRawString() }) }
    accounts.push({ family, mnemonic, accounts: list })
  }
  const wallet = phrases[0]
  const keys = await keyOf(wallet, 0)
  const mine = walletOf(keys, NETS[0][1])
  const friend = walletOf(await keyOf(phrases[1], 0), NETS[0][1]).address
  const form = (address, bounceable) => address.toString({ bounceable })

  const orders = [
    { name: 'TON, the first transfer', to: form(friend, false), amount: 1_500_000_000n, seqno: 0 },
    { name: 'TON with a memo', to: form(friend, false), amount: 1n, memo: '104882137', seqno: 1 },
    { name: 'TON to a contract', to: form(friend, true), amount: 123_456_789_012_345_678n, bounce: true, seqno: 300 },
    { name: 'TON to an address with a contract, which is not there', to: form(friend, true), amount: 5n, seqno: 2 },
    { name: 'the longest memo', to: form(friend, false), amount: 10n ** 9n, memo: 'Terima kasih! ☕ '.repeat(8).slice(0, 104), seqno: 7 },
    { name: 'USDT', to: form(friend, false), amount: 100_000_000n, token: ['status', USDT], seqno: 8 },
    { name: 'USDT with a memo', to: form(friend, true), amount: 1_429_976_002_510_000n, memo: 'user-77', token: ['status', USDT], seqno: 0 },
    { name: 'a token of the older kind', to: form(mine.address, false), amount: 1n, token: ['classic', friend], seqno: 4_000_000_000 },
  ].map(({ name, to, amount, memo, bounce = false, token, seqno }) => {
    const target = Address.parse(to)
    const payload = memo ? text(memo) : null
    const message = token
      ? internal({ to: boxOf(mine.address, token[1], token[0]), value: ATTACHED, bounce: true, body: beginCell().storeUint(0x0f8a7ea5, 32).storeUint((BigInt(UNTIL) << 32n) | BigInt(seqno), 64).storeCoins(amount).storeAddress(target).storeAddress(mine.address).storeBit(0).storeCoins(1).storeMaybeRef(payload).endCell() })
      : internal({ to: target, value: amount, bounce, body: payload ?? undefined })
    const body = beginCell().storeUint(NETS[0][1], 32).storeUint(UNTIL, 32).storeUint(seqno, 32).storeUint(0, 8).storeUint(3, 8).storeRef(beginCell().store(storeMessageRelaxed(message, { forceRef: !!(token || payload) }))).endCell()
    const signed = beginCell().storeBuffer(sign(body.hash(), keys.secretKey)).storeSlice(body.beginParse()).endCell()
    const send = external({ to: mine.address, init: seqno === 0 ? mine.init : undefined, body: signed })
    const asset = token ? token[1].toString() : 'native'
    const unsigned = JSON.stringify({ from: mine.address.toRawString(), to, token: token ? { address: asset, program: programOf(token[0]) } : null, message: hex(body.toBoc()) })
    const order = { to, asset, amount: String(amount), memo: memo ?? null, bounce: !!token || bounce, seqno, until: UNTIL, program: token ? programOf(token[0]) : null }
    return { name, order, unsigned, signed: beginCell().store(storeMessage(send, { forceRef: true })).endCell().toBoc().toString('base64'), hash: hex(beginCell().store(storeMessage(external({ to: mine.address, body: signed }), { forceRef: true })).endCell().hash()) }
  })

  const good = form(friend, false)
  const swapped = good.slice(0, 20) + (good[20] === 'A' ? 'B' : 'A') + good.slice(21)
  const slashed = Array.from({ length: 4000 }, (_, i) => Address.parseRaw(`0:${i.toString(16).padStart(64, '9e')}`).toString({ bounceable: false, urlSafe: false })).find((a) => a.includes('+') && a.includes('/'))
  return {
    about: 'TON accounts, addresses, token accounts and transfers, for the wallet contract version 4 revision 2. "unsigned" is the plan that the apps show, check and sign, "signed" the message for the network, and "hash" its ID without the contract that a first transfer brings along. These phrases are public: never send funds to them.',
    source: 'https://github.com/ton-org/ton-core and https://github.com/ton-blockchain/TEPs/blob/master/text/0074-jettons-standard.md',
    accounts,
    addresses: {
      accept: [good, form(friend, true), 'EQCxE6mUtQJKFnGfaROTKOt1lZbDiiX1kCixRv7Nw2Id_sDs'].map((address) => ({ input: address, address })).concat([{ input: slashed, address: slashed.replaceAll('+', '-').replaceAll('/', '_') }]),
      reject: [
        { input: swapped, reason: 'checksum' }, { input: good.slice(0, -1), reason: 'length' }, { input: `${good}A`, reason: 'length' }, { input: good.replace(/.$/, '!'), reason: 'character' },
        { input: friend.toString({ bounceable: false, testOnly: true }), reason: 'prefix' }, { input: friend.toRawString(), reason: 'character' }, { input: friend.toString({ bounceable: false }).toLowerCase(), reason: 'prefix' },
        { input: new Address(-1, friend.hash).toString({ bounceable: false }), reason: 'prefix' }, { input: 'TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t', reason: 'prefix' }, { input: '', reason: 'prefix' },
      ],
    },
    tokenAccounts: [mine.address, friend].flatMap((owner) => [['status', USDT], ['classic', friend]].map(([layout, master]) => ({ owner: owner.toRawString(), master: master.toRawString(), program: programOf(layout), account: boxOf(owner, master, layout).toRawString() }))),
    /** Phrases of other TON wallets, which are made in another way. */
    foreign: { accept: (await Promise.all([1, 2].map((n) => fixedTonPhrase(n)))), reject: phrases.filter((p) => p.split(' ').length === 24) },
    wallet, orders,
  }
}
/** Finds a phrase of the kind that Tonkeeper makes, always the same one for the same number. */
async function fixedTonPhrase(n) {
  const { wordlist } = await import('@scure/bip39/wordlists/english.js')
  const { createHash } = await import('node:crypto')
  for (let i = 0; ; i++) {
    const words = Array.from({ length: 24 }, (_, w) => wordlist[createHash('sha256').update(`kuncira ${n} ${i} ${w}`).digest().readUInt16BE() % 2048])
    if (await mnemonicValidate(words)) return words.join(' ')
  }
}

export async function verify(file, each) {
  const { HDWallet, CoinType, AnyAddress, TONWallet } = await initWasm()
  each(file.accounts.filter((a) => a.family === 'ton'), (v) => {
    const wallet = HDWallet.createWithMnemonic(v.mnemonic, '')
    for (const a of v.accounts) assert.equal(AnyAddress.createWithPublicKey(wallet.getKey(CoinType.ton, a.path).getPublicKeyEd25519(), CoinType.ton).description(), a.address)
  })
  each(file.accounts.filter((a) => a.family === 'ton-testnet'), (v) => {
    const wallet = HDWallet.createWithMnemonic(v.mnemonic, '')
    for (const a of v.accounts) { const init = Cell.fromBase64(TONWallet.buildV4R2StateInit(wallet.getKey(CoinType.ton, a.path).getPublicKeyEd25519(), 0, 698983188)); assert.equal(`0:${hex(init.hash())}`, a.account) }
  })
  each(file.addresses.accept, (v) => assert.ok(AnyAddress.isValid(v.input, CoinType.ton), v.input))
  each(file.addresses.reject.filter((v) => ['checksum', 'length', 'character'].includes(v.reason) && !v.input.includes(':')), (v) => assert.ok(!AnyAddress.isValid(v.input, CoinType.ton), v.input))
  const wallet = HDWallet.createWithMnemonic(file.wallet, '')
  const key = wallet.getKey(CoinType.ton, "m/44'/607'/0'").getPublicKeyEd25519()
  each(file.orders, (v) => {
    const root = Cell.fromBase64(v.signed)
    const s = root.refs.at(-1).beginParse()
    const signature = s.loadBuffer(64)
    const body = Cell.fromHex(JSON.parse(v.unsigned).message)
    assert.ok(s.asCell().equals(body), v.name)
    const pem = createPublicKey({ key: Buffer.concat([Buffer.from('302a300506032b6570032100', 'hex'), Buffer.from(key.data())]), format: 'der', type: 'spki' })
    assert.ok(verifySignature(null, body.hash(), pem, signature), v.name)
    if (v.order.seqno === 0) assert.equal(hex(root.refs[0].hash()), hex(Cell.fromBase64(TONWallet.buildV4R2StateInit(key, 0, 698983191)).hash()))
  })
}
