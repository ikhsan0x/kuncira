// Sui test vectors: made with Mysten's own library, and verified with Trust Wallet Core and OpenSSL.
import assert from 'node:assert/strict'
import { createHash, createPublicKey, verify as verifySignature } from 'node:crypto'
import { readFileSync } from 'node:fs'
import { bcs } from '@mysten/sui/bcs'
import { Ed25519Keypair } from '@mysten/sui/keypairs/ed25519'
import { Transaction } from '@mysten/sui/transactions'
import { toBase58 } from '@mysten/sui/utils'
import { initWasm, TW } from '@trustwallet/wallet-core'

const SPEC = 'abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about'
const { networks } = JSON.parse(readFileSync(new URL('../shared/networks.json', import.meta.url), 'utf8'))
const main = networks.find((n) => n.id === 'sui')
const SUI = `0x${'2'.padStart(64, '0')}::sui::SUI`
const USDC = main.tokens[0].address
const pairOf = (mnemonic, account) => Ed25519Keypair.deriveKeypair(mnemonic, `m/44'/784'/${account}'/0'/0'`)
/** A version of a coin object that never existed. */
const ref = (salt, version) => ({ id: `0x${createHash('sha256').update(`object ${salt}`).digest('hex')}`, version: String(version), digest: toBase58(createHash('sha256').update(`digest ${salt}`).digest()) })
const gasOf = (r) => ({ objectId: r.id, version: r.version, digest: r.digest })

/** The same programs as web/src/lib/chain/sui/transaction.ts, written with the official library. */
async function build(o) {
  const t = new Transaction()
  t.setSender(o.sender)
  const own = o.coins.map((c) => t.objectRef(gasOf(c)))
  const withdrawn = o.held === '0' ? null : t.withdrawal({ amount: BigInt(o.held), type: o.coin })
  const whole = !o.coins.length && withdrawn
  const amount = whole ? null : t.pure.u64(BigInt(o.amount))
  const to = t.pure.address(o.to)
  let coin
  if (withdrawn) [coin] = t.moveCall({ target: '0x2::coin::redeem_funds', typeArguments: [o.coin], arguments: [withdrawn] })
  if (o.coins.length) {
    const rest = [...own.slice(1), ...(coin ? [coin] : [])]
    if (rest.length) t.mergeCoins(own[0], rest);
    [coin] = t.moveCall({ target: '0x2::coin::split', typeArguments: [o.coin], arguments: [own[0], amount] })
  } else if (!withdrawn) [coin] = t.splitCoins(t.gas, [amount])
  t.transferObjects([coin], to)
  t.setGasPrice(BigInt(o.price))
  t.setGasBudget(BigInt(o.budget))
  t.setGasPayment(o.gas.map(gasOf))
  t.setExpiration(o.gas.length ? { Epoch: o.last } : { ValidDuring: { minEpoch: o.first, maxEpoch: o.last, minTimestamp: null, maxTimestamp: null, chain: main.genesis, nonce: o.nonce } })
  return t.build()
}

export async function generate(phrases) {
  const accounts = [SPEC, ...phrases].map((mnemonic) => ({ mnemonic, accounts: [0, 1, 9].map((index) => ({ index, path: `m/44'/784'/${index}'/0'/0'`, address: pairOf(mnemonic, index).toSuiAddress() })) }))
  const pair = pairOf(phrases[0], 0)
  const base = { sender: pair.toSuiAddress(), to: pairOf(phrases[1], 0).toSuiAddress(), coin: SUI, amount: '1500000000', coins: [], held: '0', gas: [ref('g', 7)], price: '100', budget: '2591200', first: 0, last: 1350, nonce: 0 }
  const day = { gas: [], first: 1350, last: 1351, nonce: 4_294_967_295 }
  const cases = [
    ['SUI, cut from the coins that pay the fee', { gas: [ref('g', 7), ref('h', 1157410814)] }],
    ['SUI, from the balance of the address', { ...day, held: '1500000000' }],
    ['SUI, from coins and the balance', { ...day, coins: [ref(1, 1), ref(2, 2)], held: '500000000' }],
    ['SUI from a coin, with the fee from the balance', { ...day, coins: [ref(3, 3)] }],
    ['USDC from one coin', { coin: USDC, coins: [ref(4, 4)], amount: '1' }],
    ['USDC from three coins', { coin: USDC, coins: [ref(5, 5), ref(6, 6), ref(7, '18446744073709551615')], amount: '18446744073709551615' }],
    ['USDC from the balance', { coin: USDC, held: '25000000', amount: '25000000' }],
    ['USDC from everything, with the fee from the balance', { ...day, coin: USDC, coins: [ref(8, 8), ref(9, 9)], held: '5', amount: '10' }],
    ['more coins than fit into one byte', { coin: USDC, coins: Array.from({ length: 130 }, (_, i) => ref(`m${i}`, i + 1)), amount: '10' }],
  ]
  const transactions = await Promise.all(cases.map(async ([name, part]) => {
    const order = { ...base, ...part }
    const bytes = await build(order)
    const { signature } = await pair.signTransaction(bytes)
    return { name, order, unsigned: Buffer.from(bytes).toString('base64'), signature, id: await Transaction.from(bytes).getDigest() }
  }))
  // Programs that this wallet never writes.
  const other = async (name, change) => { const t = Transaction.from(Buffer.from(transactions[0].unsigned, 'base64')); change(t); return { name, unsigned: Buffer.from(await t.build()).toString('base64') } }
  const refused = await Promise.all([
    other('a second recipient', (t) => t.transferObjects([t.gas], base.sender)),
    other('no end', (t) => t.setExpiration({ None: true })),
    other('somebody else pays the fee', (t) => t.setGasOwner(base.to)),
    other('another program', (t) => t.moveCall({ target: '0x5::sui_system::request_add_stake', arguments: [] })),
  ])
  const good = accounts[0].accounts[0].address
  return {
    about: 'Sui accounts, addresses and transfers. "order" is what a transfer does, "unsigned" its bytes, "signature" what the servers want beside them, and "id" its digest. These phrases are public: never send funds to them.',
    source: 'https://docs.sui.io/concepts/cryptography/transaction-auth and https://docs.sui.io/onchain-finance/asset-custody/address-balances/using-address-balances',
    accounts,
    addresses: {
      accept: [{ input: good, address: good }, { input: `0x${good.slice(2).toUpperCase()}`, address: good }],
      reject: [{ input: good.slice(0, -1), reason: 'short' }, { input: `${good}0`, reason: 'long' }, { input: good.replace(/.$/, 'g'), reason: 'character' }, { input: '0x70997970C51812dc3A010C7d01b50e0d17dc79C8', reason: 'short' }, { input: '0x2', reason: 'short' }, { input: `0x${'2'.padStart(64, '0')}`, reason: 'zero' }, { input: good.slice(2), reason: 'prefix' }, { input: '', reason: 'prefix' }],
      coins: [{ input: '0x2::sui::SUI', coin: SUI }, { input: USDC.toUpperCase().replace('::USDC::USDC', '::usdc::USDC').replace('0X', '0x'), coin: USDC }],
      noCoins: ['0x2', '0x2::sui', `${USDC}<0x2::sui::SUI>`, 'usdc::USDC', ''],
    },
    wallet: phrases[0], transactions, refused,
  }
}

export async function verify(file, each) {
  const core = await initWasm()
  const { HDWallet, CoinType, AnyAddress, AnySigner, Hash } = core
  const key = (mnemonic, path) => HDWallet.createWithMnemonic(mnemonic, '').getKey(CoinType.sui, path)
  each(file.accounts, (v) => {
    // The first account is the address that Trust Wallet itself shows.
    assert.equal(HDWallet.createWithMnemonic(v.mnemonic, '').getAddressForCoin(CoinType.sui), v.accounts[0].address)
    for (const a of v.accounts) assert.equal(AnyAddress.createWithPublicKey(key(v.mnemonic, a.path).getPublicKeyEd25519(), CoinType.sui).description(), a.address)
  })
  each(file.addresses.accept, (v) => assert.ok(AnyAddress.isValid(v.input.toLowerCase(), CoinType.sui), v.input))
  const signer = key(file.wallet, "m/44'/784'/0'/0'/0'")
  const pem = createPublicKey({ key: Buffer.concat([Buffer.from('302a300506032b6570032100', 'hex'), Buffer.from(signer.getPublicKeyEd25519().data())]), format: 'der', type: 'spki' })
  each(file.transactions, (v) => {
    const bytes = Buffer.from(v.unsigned, 'base64')
    const digest = Hash.blake2b(Buffer.concat([Buffer.from([0, 0, 0]), bytes]), 32)
    assert.ok(verifySignature(null, digest, pem, Buffer.from(v.signature, 'base64').subarray(1, 65)), v.name)
    assert.equal(toBase58(Hash.blake2b(Buffer.concat([Buffer.from('TransactionData::'), bytes]), 32)), v.id)
    const input = TW.Sui.Proto.SigningInput.encode({ privateKey: signer.data(), signDirectMessage: { unsignedTxMsg: v.unsigned } }).finish()
    assert.equal(TW.Sui.Proto.SigningOutput.decode(AnySigner.sign(input, CoinType.sui)).signature, v.signature, v.name)
    // What the bytes say, read back with the official format.
    const { sender, gasData, kind, expiration } = bcs.TransactionData.parse(bytes).V1
    assert.deepEqual([sender, String(gasData.price), String(gasData.budget), gasData.payment.length, kind.ProgrammableTransaction.inputs.filter((i) => i.Object).length], [v.order.sender, v.order.price, v.order.budget, v.order.gas.length, v.order.coins.length])
    assert.equal(Number(expiration.Epoch ?? expiration.ValidDuring.maxEpoch), v.order.last)
  })
}
