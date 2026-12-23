// Dogecoin test vectors: made with bitcoinjs-lib, and verified with Trust Wallet Core and OpenSSL.
import assert from 'node:assert/strict'
import { createHash, createPublicKey, verify as verifySignature } from 'node:crypto'
import { mnemonicToSeedSync } from '@scure/bip39'
import { initWasm } from '@trustwallet/wallet-core'
import { BIP32Factory } from 'bip32'
import { networks, payments, script as scripts, Transaction } from 'bitcoinjs-lib'
import ECPairFactory from 'ecpair'
import * as ecc from 'tiny-secp256k1'
import { choose, earlier } from './vectors-bitcoin.mjs'

const bip32 = BIP32Factory(ecc)
const ECPair = ECPairFactory(ecc)
const network = (pubKeyHash, scriptHash, wif) => ({ messagePrefix: '\x19Dogecoin Signed Message:\n', bech32: '', bip32: networks.bitcoin.bip32, pubKeyHash, scriptHash, wif })
const COINS = { dogecoin: [3, network(0x1e, 0x16, 0x9e)], 'dogecoin-testnet': [1, network(0x71, 0xc4, 0xf1)] }
const SPEC = 'abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about'
const SEQUENCE = 0xfffffffd
/** Weights of a transaction, an input and the change, and the least coin that the wallet spends or keeps. */
const [WEIGHTS, SMALLEST] = [[40, 592, 136], 10_000_000]
const nodeOf = (mnemonic, type, account) => bip32.fromSeed(mnemonicToSeedSync(mnemonic)).derivePath(`m/44'/${type}'/${account}'/0/0`)
const pay = (node, network) => payments.p2pkh({ pubkey: node.publicKey, network })

export function generate(phrases) {
  const accounts = [SPEC, ...phrases].flatMap((mnemonic) => Object.entries(COINS).map(([family, [type, network]]) => ({
    family, mnemonic, accounts: [0, 1, 9].map((index) => ({ index, path: `m/44'/${type}'/${index}'/0/0`, address: pay(nodeOf(mnemonic, type, index), network).address })),
  })))
  const [type, doge] = COINS.dogecoin
  const wallet = phrases[0]
  const node = nodeOf(wallet, type, 0)
  const friend = nodeOf(phrases[1], type, 0)
  const kinds = { p2pkh: pay(friend, doge), p2sh: payments.p2sh({ redeem: payments.p2ms({ m: 1, pubkeys: [friend.publicKey, node.publicKey], network: doge }), network: doge }) }
  const mine = pay(node, doge)
  const other = payments.p2pkh({ hash: Buffer.alloc(20, 7) }).output
  const cases = [
    ['one input, with change', [500_000_000], 'p2pkh', 200_000_000, [1, 0]],
    ['change comes first', [90_000_000_000], 'p2sh', 1_234_567_890, [0, 0]],
    ['three inputs', [3_000_000_000, 2_000_000_000, 1_500_000_000], 'p2pkh', 6_000_000_000, [1, 0]],
    ['no change', [1_000_000_000], 'p2pkh', 999_000_000, null],
    ['more than fits into 53 bits', [9_900_000_000_000_000], 'p2sh', 9_800_000_000_000_001, [1, 0]],
  ]
  const plans = cases.map(([name, values, kind, amount, change], n) => {
    const { address, output } = kinds[kind]
    const sources = values.map((value, i) => {
      const tx = earlier(i % 2 ? [[mine.output, value]] : [[other, 5000], [mine.output, value]], (n * 10 + i) * 2)
      return { tx, vout: i % 2 ? 0 : 1, path: [0, 0], value }
    }).sort((a, b) => (a.tx.getId() < b.tx.getId() ? -1 : 1))
    const total = values.reduce((a, c) => a + BigInt(c), 0n)
    const fee = change ? 226_000n + BigInt(n) : total - BigInt(amount)
    const outputs = [[output, BigInt(amount)]]
    if (change) outputs.splice(change[0], 0, [mine.output, total - BigInt(amount) - fee])
    const tx = new Transaction()
    tx.version = 2
    for (const s of sources) tx.addInput(s.tx.getHash(), s.vout, SEQUENCE)
    for (const [script, value] of outputs) tx.addOutput(script, value)
    const unsigned = JSON.stringify({ tx: tx.toHex(), inputs: sources.map((s) => ({ path: s.path, from: s.tx.toHex() })), change })
    const pair = ECPair.fromPrivateKey(node.privateKey)
    // Every signature covers the transaction without the other ones, so all are made before any is put in.
    const proofs = sources.map((_, i) => scripts.compile([scripts.signature.encode(pair.sign(tx.hashForSignature(i, mine.output, Transaction.SIGHASH_ALL)), Transaction.SIGHASH_ALL), pair.publicKey]))
    proofs.forEach((proof, i) => tx.setInputScript(i, proof))
    return { name, to: address, amount: String(amount), fee: String(fee), inputs: sources.map((s) => ({ txid: s.tx.getId(), vout: s.vout, path: s.path, value: String(s.value), from: s.tx.toHex() })), change, unsigned, signed: tx.toHex(), hash: tx.getId() }
  })
  const selections = [
    ['the smallest coin that is enough', [50_000_000_000, 6_000_000_000, 9_000_000_000], 5_000_000_000, 25, 1_000_000],
    ['the largest coins first', [3_000_000_000, 2_000_000_000, 4_000_000_000], 6_500_000_000, 23, 14_000_000],
    ['small coins are left alone', [2_000_000, 9_999_999, 10_000_000, 5_000_000_000], 'all', 25, 1_000_000],
    ['change that is not worth keeping', [5_010_000_000], 5_000_000_000, 25, 1_000_000],
    ['exactly enough', [5_000_192_000], 5_000_000_000, 25, 1_000_000],
    ['one unit too little', [5_000_191_999], 5_000_000_000, 25, 1_000_000],
  ].map(([name, values, target, size, rate]) => ({ name, values, target, script: size, rate, result: choose(SMALLEST, values, target, size, rate, WEIGHTS) }))

  const good = accounts[0].accounts[0].address
  const swap = (address, at, by) => address.slice(0, at) + by + address.slice(at + 1)
  return {
    about: 'Dogecoin accounts, addresses, coin selection and transactions. An account is one address. "unsigned" is the plan that the apps show, check and sign, and "hash" the ID of the signed transaction. These phrases are public: never send funds to them.',
    source: 'https://github.com/dogecoin/dogecoin/blob/master/src/chainparams.cpp',
    accounts,
    addresses: {
      accept: [kinds.p2pkh.address, kinds.p2sh.address, good, 'DH5yaieqoZN36fDVciNyRueRGvGLR3mr7L'].map((address) => ({ input: address, address })),
      reject: [
        { input: swap(good, 10, good[10] === 'x' ? 'y' : 'x'), reason: 'checksum' }, { input: good.slice(0, -1), reason: 'checksum' }, { input: swap(good, 5, '0'), reason: 'character' }, { input: good.slice(0, 20), reason: 'length' },
        { input: '1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2', reason: 'prefix' }, { input: 'LM2WMpR1Rp6j3Sa59cMXMs1SPzj9eXpGc1', reason: 'prefix' }, { input: accounts[1].accounts[0].address, reason: 'prefix' },
        { input: 'bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu', reason: 'prefix' }, { input: '0x70997970C51812dc3A010C7d01b50e0d17dc79C8', reason: 'prefix' }, { input: '', reason: 'prefix' },
      ],
    },
    wallet, selections, plans,
  }
}

export async function verify(file, each) {
  const core = await initWasm()
  const { HDWallet, CoinType, AnyAddress, HexCoding } = core
  const sha256 = (b) => createHash('sha256').update(b).digest()
  each(file.accounts.filter((a) => a.family === 'dogecoin'), (v) => {
    const wallet = HDWallet.createWithMnemonic(v.mnemonic, '')
    // The first account is the address that Trust Wallet itself shows.
    assert.equal(wallet.getAddressForCoin(CoinType.dogecoin), v.accounts[0].address)
    for (const a of v.accounts) assert.equal(core.BitcoinAddress.createWithPublicKey(wallet.getKey(CoinType.dogecoin, a.path).getPublicKeySecp256k1(true), CoinType.dogecoin.p2pkhPrefix?.() ?? 0x1e).description(), a.address)
  })
  each(file.addresses.accept, (v) => assert.ok(AnyAddress.isValid(v.input, CoinType.dogecoin), v.input))
  each(file.addresses.reject, (v) => assert.ok(!AnyAddress.isValid(v.input, CoinType.dogecoin), v.input))
  const key = HDWallet.createWithMnemonic(file.wallet, '').getKey(CoinType.dogecoin, "m/44'/3'/0'/0/0")
  const shown = HexCoding.encode(key.getPublicKeySecp256k1(true).data()).slice(2)
  const point = Buffer.from(HexCoding.encode(key.getPublicKeySecp256k1(true).uncompressed().data()).slice(2), 'hex')
  const pem = createPublicKey({ key: Buffer.concat([Buffer.from('3056301006072a8648ce3d020106052b8104000a034200', 'hex'), point]), format: 'der', type: 'spki' })
  const code = Buffer.concat([Buffer.from('76a914', 'hex'), createHash('ripemd160').update(sha256(Buffer.from(shown, 'hex'))).digest(), Buffer.from('88ac', 'hex')])
  each(file.plans, (v) => {
    // The signed bytes are read here by hand, so that nothing is shared with the libraries above.
    const raw = Buffer.from(v.signed, 'hex')
    assert.equal(sha256(sha256(raw)).reverse().toString('hex'), v.hash)
    let at = 4
    const take = (n) => raw.subarray(at, (at += n))
    const count = () => { const n = take(1)[0]; assert.ok(n < 253); return n }
    const inputs = Array.from({ length: count() }, () => ({ outpoint: take(36), script: take(count()), sequence: take(4) }))
    const rest = raw.subarray(at)
    const outputs = Array.from({ length: count() }, () => ({ value: take(8).readBigUInt64LE(), script: take(count()) }))
    assert.equal(at, raw.length - 4)
    inputs.forEach((input, i) => {
      assert.equal(Buffer.from(input.outpoint.subarray(0, 32)).reverse().toString('hex'), v.inputs[i].txid)
      const signature = input.script.subarray(1, 1 + input.script[0])
      assert.equal(input.script.subarray(2 + input.script[0]).toString('hex'), shown)
      const covered = Buffer.concat([raw.subarray(0, 4), Buffer.from([inputs.length]), ...inputs.flatMap((x, n) => [x.outpoint, n === i ? Buffer.concat([Buffer.from([code.length]), code]) : Buffer.from([0]), x.sequence]), rest, Buffer.from([1, 0, 0, 0])])
      assert.equal(signature.at(-1), 1)
      assert.ok(verifySignature('sha256', sha256(covered), pem, signature.subarray(0, -1)), v.name) // hashes once more by itself
    })
    assert.equal((v.inputs.reduce((n, i) => n + BigInt(i.value), 0n) - outputs.reduce((n, o) => n + o.value, 0n)).toString(), v.fee)
  })
}
