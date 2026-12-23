// Bitcoin test vectors: made with bitcoinjs-lib and the examples of BIP-84, and verified with Trust Wallet Core and OpenSSL.
import assert from 'node:assert/strict'
import { createHash, createPublicKey, verify as verifySignature } from 'node:crypto'
import { mnemonicToSeedSync } from '@scure/bip39'
import { initWasm } from '@trustwallet/wallet-core'
import { BIP32Factory } from 'bip32'
import { address as codec, initEccLib, networks, payments, script as scripts, Transaction } from 'bitcoinjs-lib'
import ECPairFactory from 'ecpair'
import * as ecc from 'tiny-secp256k1'

initEccLib(ecc)
const bip32 = BIP32Factory(ecc)
const ECPair = ECPairFactory(ecc)
const hex = (bytes) => Buffer.from(bytes).toString('hex')
const COINS = [['bitcoin', 0, networks.bitcoin], ['bitcoin-testnet', 1, networks.testnet]]
const SPEC = 'abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about'
const SEQUENCE = 0xfffffffd
const HEIGHT = 981278
/** A Taproot address whose key would be the number 5, which is no point of the curve. */
const OFF_CURVE = codec.toBech32(Buffer.alloc(32).fill(5, 31), 1, 'bc')
assert.ok(!ecc.isXOnlyPoint(Buffer.alloc(32).fill(5, 31)))

const nodeOf = (mnemonic, type, account) => bip32.fromSeed(mnemonicToSeedSync(mnemonic)).derivePath(`m/84'/${type}'/${account}'`)
const pay = (node, [branch, index], network) => payments.p2wpkh({ pubkey: node.derive(branch).derive(index).publicKey, network })

/** An earlier transaction that pays these scripts, from a coin that never existed. */
function earlier(outputs, salt) {
  const tx = new Transaction()
  tx.addInput(createHash('sha256').update(`kuncira ${salt}`).digest(), 0, 0xffffffff, scripts.compile([Buffer.alloc(71, 1), Buffer.alloc(33, 2)]))
  for (const [script, value] of outputs) tx.addOutput(script, BigInt(value))
  if (salt % 2) tx.setWitness(0, [Buffer.alloc(71, 3), Buffer.alloc(33, 2)]) // the ID leaves this part out
  return tx
}

/** The rules of web/src/lib/chain/bitcoin/select.ts, written a second time. */
function choose(values, target, size, rate) {
  const fee = (n, change) => { const weight = 42 + 272 * n + 36 + 4 * size + (change ? 36 + 88 : 0); return Math.ceil((weight * rate) / 4000) }
  const cost = Math.floor((272 * rate) / 4000)
  const useful = values.filter((v) => v >= 1000 && v > cost).sort((a, b) => b - a)
  const sum = (l) => l.reduce((a, b) => a + b, 0)
  if (target === 'all') return useful.length && sum(useful) > fee(useful.length) ? { inputs: useful, amount: sum(useful) - fee(useful.length), fee: fee(useful.length), change: 0 } : null
  const enough = useful.filter((v) => v >= target + fee(1))
  let inputs = enough.length ? [Math.min(...enough)] : []
  if (!inputs.length) for (let n = 1; n <= useful.length; n++) if (sum(useful.slice(0, n)) >= target + fee(n)) { inputs = useful.slice(0, n); break }
  if (!inputs.length) return null
  const change = sum(inputs) - target - fee(inputs.length, true)
  return change >= 1000 && change > cost ? { inputs, amount: target, fee: fee(inputs.length, true), change } : { inputs, amount: target, fee: sum(inputs) - target, change: 0 }
}

export function generate(phrases) {
  const accounts = [SPEC, ...phrases].flatMap((mnemonic) => COINS.map(([family, type, network]) => ({
    family, mnemonic,
    accounts: [0, 1, 9].map((index) => {
      const node = nodeOf(mnemonic, type, index)
      return { index, path: `m/84'/${type}'/${index}'`, publicKey: node.neutered().toBase58(), receive: [0, 1, 2, 25].map((i) => ({ index: i, address: pay(node, [0, i], network).address })), change: [0, 1].map((i) => ({ index: i, address: pay(node, [1, i], network).address })) }
    }),
  })))
  // The examples printed in BIP-84.
  assert.deepEqual([accounts[0].accounts[0].receive[0].address, accounts[0].accounts[0].receive[1].address, accounts[0].accounts[0].change[0].address], ['bc1qcr8te4kr609gcawutmrza0j4xv80jy8z306fyu', 'bc1qnjg0jd8228aq7egyzacy8cys3knf9xvrerkf9g', 'bc1q8c6fshw2dlwun7ekn9qwf37cu2rn755upcp6el'])

  const wallet = phrases[0]
  const node = nodeOf(wallet, 0, 0)
  const friend = nodeOf(phrases[1], 0, 0)
  const key = friend.derive(0).derive(0).publicKey
  const kinds = {
    p2wpkh: payments.p2wpkh({ pubkey: key }), p2pkh: payments.p2pkh({ pubkey: key }), p2sh: payments.p2sh({ redeem: payments.p2wpkh({ pubkey: key }) }),
    p2wsh: payments.p2wsh({ redeem: payments.p2pk({ pubkey: key }) }), p2tr: { address: 'bc1p5cyxnuxmeuwuvkwfem96lqzszd02n6xdcjrs20cac6yqjjwudpxqkedrcr', output: codec.toOutputScript('bc1p5cyxnuxmeuwuvkwfem96lqzszd02n6xdcjrs20cac6yqjjwudpxqkedrcr') },
  }
  const other = payments.p2pkh({ hash: Buffer.alloc(20, 7) }).output
  const cases = [
    ['one input, with change', [[0, 0, 100_000]], 'p2wpkh', 40_000, 500, [1, 0]],
    ['change comes first', [[0, 3, 100_000]], 'p2pkh', 40_000, 1000, [0, 4]],
    ['three inputs from both branches', [[0, 0, 30_000], [1, 7, 20_000], [0, 25, 15_000]], 'p2sh', 60_000, 200, [1, 1]],
    ['no change', [[0, 1, 50_000]], 'p2wsh', 49_000, 1000, null],
    ['to a Taproot address', [[1, 0, 2_100_000_000_000_000]], 'p2tr', 2_099_999_999_000_000, 1000, null],
  ]
  const plans = cases.map(([name, coins, kind, amount, , change], n) => {
    const { address, output } = kinds[kind]
    const sources = coins.map(([branch, index, value], i) => {
      const mine = pay(node, [branch, index], networks.bitcoin).output
      const tx = earlier(i % 2 ? [[mine, value]] : [[other, 5000], [mine, value]], n * 10 + i)
      return { tx, vout: i % 2 ? 0 : 1, path: [branch, index], value }
    }).sort((a, b) => (a.tx.getId() < b.tx.getId() ? -1 : 1))
    const total = coins.reduce((a, c) => a + c[2], 0)
    const fee = change ? 333 + n : total - amount
    const outputs = [[output, amount]]
    if (change) outputs.splice(change[0], 0, [pay(node, [1, change[1]], networks.bitcoin).output, total - amount - fee])
    const tx = new Transaction()
    tx.version = 2
    tx.locktime = HEIGHT
    for (const s of sources) tx.addInput(s.tx.getHash(), s.vout, SEQUENCE)
    for (const [script, value] of outputs) tx.addOutput(script, BigInt(value))
    const unsigned = JSON.stringify({ tx: tx.toHex(), inputs: sources.map((s) => ({ path: s.path, from: s.tx.toHex() })), change })
    sources.forEach((s, i) => {
      const pair = ECPair.fromPrivateKey(node.derive(s.path[0]).derive(s.path[1]).privateKey)
      const code = payments.p2pkh({ pubkey: pair.publicKey }).output
      const hash = tx.hashForWitnessV0(i, code, BigInt(s.value), Transaction.SIGHASH_ALL)
      tx.setWitness(i, [scripts.signature.encode(pair.sign(hash), Transaction.SIGHASH_ALL), pair.publicKey])
    })
    return { name, to: address, amount: String(amount), fee: String(fee), inputs: sources.map((s) => ({ txid: s.tx.getId(), vout: s.vout, path: s.path, value: String(s.value), from: s.tx.toHex() })), change, unsigned, signed: tx.toHex(), hash: tx.getId() }
  })

  const selections = [
    ['the smallest coin that is enough', [500_000, 60_000, 90_000], 50_000, 22, 1000],
    ['the largest coins first', [30_000, 20_000, 40_000], 65_000, 25, 500],
    ['small coins are left alone', [900, 999, 1000, 50_000], 'all', 22, 200],
    ['coins that cost more than they hold', [1500, 90_000], 'all', 34, 50_000],
    ['change that is not worth keeping', [51_000], 50_000, 22, 1000],
    ['exactly enough', [50_110], 50_000, 22, 1000],
    ['one satoshi too little', [50_109], 50_000, 22, 1000],
    ['nothing at all', [], 1000, 22, 1000],
    ['a fraction of a satoshi for each byte', [100_000, 3000], 101_000, 23, 213],
  ].map(([name, values, target, size, rate]) => ({ name, values, target, script: size, rate, result: choose(values, target, size, rate) }))

  const good = accounts[0].accounts[0].receive[0].address
  return {
    about: 'Bitcoin accounts, addresses, coin selection and transactions. An account is its extended public key. "unsigned" is the plan that the apps show, check and sign, and "hash" the ID of the signed transaction. These phrases are public: never send funds to them.',
    source: 'https://github.com/bitcoin/bips/blob/master/bip-0084.mediawiki and bip-0173.mediawiki, bip-0350.mediawiki',
    accounts,
    addresses: {
      accept: [...Object.values(kinds).map((k) => k.address), good, '1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2', '3J98t1WpEZ73CNmQviecrnyiWrnqRhWNLy'].map((address) => ({ input: address, address })).concat([{ input: good.toUpperCase(), address: good }]),
      reject: [
        { input: good.slice(0, -1) + 'v', reason: 'checksum' }, { input: good.slice(0, 20) + good.slice(21), reason: 'length' }, { input: 'bc1q' + good.slice(4).toUpperCase(), reason: 'character' },
        { input: '1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN3', reason: 'checksum' }, { input: '3J98t1WpEZ73CNmQviecrnyiWrnqRhWNL', reason: 'checksum' },
        { input: 'tb1qw508d6qejxtdg4y5r3zarvary0c5xw7kxpjzsx', reason: 'prefix' }, { input: 'mipcBbFg9gMiCh81Kj8tqqdgoZub1ZJRfn', reason: 'prefix' }, { input: 'ltc1qw508d6qejxtdg4y5r3zarvary0c5xw7kgmn4n9', reason: 'prefix' },
        { input: 'bc1p5cyxnuxmeuwuvkwfem96lqzszd02n6xdcjrs20cac6yqjjwudpxqkedrcs', reason: 'checksum' }, { input: 'bc1zw508d6qejxtdg4y5r3zarvaryvaxxpcs', reason: 'length' },
        // Well formed, but no key exists for it, so its coins would be lost.
        { input: OFF_CURVE, reason: 'checksum' },
        { input: '0x70997970C51812dc3A010C7d01b50e0d17dc79C8', reason: 'prefix' }, { input: '', reason: 'prefix' },
      ],
    },
    wallet, height: HEIGHT, selections, plans,
  }
}

export async function verify(file, each) {
  const core = await initWasm()
  const { HDWallet, CoinType, AnyAddress, Purpose, HDVersion, HexCoding } = core
  const sha256 = (b) => createHash('sha256').update(b).digest()
  each(file.accounts.filter((a) => a.family === 'bitcoin'), (v) => {
    const wallet = HDWallet.createWithMnemonic(v.mnemonic, '')
    for (const a of v.accounts) {
      assert.equal(wallet.getExtendedPublicKeyAccount(Purpose.bip84, CoinType.bitcoin, core.Derivation.default, HDVersion.xpub, a.index), a.publicKey)
      for (const [branch, list] of [[0, a.receive], [1, a.change]]) for (const { index, address } of list) {
        const key = wallet.getKey(CoinType.bitcoin, `${a.path}/${branch}/${index}`).getPublicKeySecp256k1(true)
        assert.equal(core.SegwitAddress.createWithPublicKey(core.HRP.bitcoin, key).description(), address)
      }
    }
  })
  each(file.addresses.accept, (v) => assert.ok(AnyAddress.isValid(v.input, CoinType.bitcoin), v.input))
  each(file.addresses.reject, (v) => assert.ok(!AnyAddress.isValid(v.input, CoinType.bitcoin) || v.reason !== 'checksum' || v.input === OFF_CURVE, v.input))
  const wallet = HDWallet.createWithMnemonic(file.wallet, '')
  each(file.plans, (v) => {
    const raw = Buffer.from(v.signed, 'hex')
    let at = 0
    const take = (n) => raw.subarray(at, (at += n))
    const count = () => { const n = take(1)[0]; assert.ok(n < 253); return n }
    // The signed bytes are read here by hand, so that nothing is shared with the libraries above.
    const version = take(4); assert.deepEqual([...take(2)], [0, 1])
    const inputs = Array.from({ length: count() }, () => ({ outpoint: take(36), script: take(count()), sequence: take(4) }))
    const start = at
    const outputs = Array.from({ length: count() }, () => ({ value: take(8), script: take(count()) }))
    const body = raw.subarray(start + 1, at)
    const witnesses = inputs.map(() => Array.from({ length: count() }, () => take(count())))
    const lock = take(4); assert.equal(at, raw.length)
    const twice = (...parts) => sha256(sha256(Buffer.concat(parts)))
    const id = twice(version, Buffer.from([inputs.length]), ...inputs.flatMap((i) => [i.outpoint, Buffer.from([0]), i.sequence]), Buffer.from([outputs.length]), body, lock).reverse().toString('hex')
    assert.equal(id, v.hash)
    assert.equal(lock.readUInt32LE(), file.height)
    inputs.forEach((input, i) => {
      const want = v.inputs[i]
      assert.equal(Buffer.from(input.outpoint.subarray(0, 32)).reverse().toString('hex'), want.txid)
      const key = wallet.getKey(CoinType.bitcoin, `m/84'/0'/0'/${want.path.join('/')}`).getPublicKeySecp256k1(true)
      const [signature, shown] = witnesses[i]
      assert.equal(HexCoding.encode(key.data()).slice(2), shown.toString('hex'))
      const value = Buffer.alloc(8); value.writeBigUInt64LE(BigInt(want.value))
      const code = Buffer.concat([Buffer.from('1976a914', 'hex'), createHash('ripemd160').update(sha256(shown)).digest(), Buffer.from('88ac', 'hex')])
      const digest = Buffer.concat([version, twice(...inputs.map((x) => x.outpoint)), twice(...inputs.map((x) => x.sequence)), input.outpoint, code, value, input.sequence, twice(body), lock, Buffer.from([1, 0, 0, 0])])
      const point = Buffer.from(HexCoding.encode(key.uncompressed().data()).slice(2), 'hex')
      const pem = createPublicKey({ key: Buffer.concat([Buffer.from('3056301006072a8648ce3d020106052b8104000a034200', 'hex'), point]), format: 'der', type: 'spki' })
      assert.ok(verifySignature('sha256', sha256(digest), pem, signature.subarray(0, -1)), v.name) // hashes once more by itself
    })
    const paid = v.inputs.reduce((n, i) => n + BigInt(i.value), 0n) - outputs.reduce((n, o) => n + o.value.readBigUInt64LE(), 0n)
    assert.equal(paid.toString(), v.fee)
  })
}
