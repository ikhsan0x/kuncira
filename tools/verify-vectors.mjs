// Verifies the shared vectors with libraries other than the one that generated them.
import { readFileSync } from 'node:fs'
import assert from 'node:assert/strict'
import { HDKey } from '@scure/bip32'
import { entropyToMnemonic, mnemonicToEntropy, mnemonicToSeedSync, validateMnemonic } from '@scure/bip39'
import { wordlist } from '@scure/bip39/wordlists/english.js'
import { getAddress, getBytes, HDNodeWallet, id, Interface, Transaction, TypedDataEncoder, Wallet } from 'ethers'
import * as bitcoin from './vectors-bitcoin.mjs'
import * as dogecoin from './vectors-dogecoin.mjs'
import * as sui from './vectors-sui.mjs'
import * as xrp from './vectors-xrp.mjs'
import * as solana from './vectors-solana.mjs'
import * as ton from './vectors-ton.mjs'
import * as tron from './vectors-tron.mjs'

const load = (name) => JSON.parse(readFileSync(new URL(`../shared/test-vectors/${name}.json`, import.meta.url), 'utf8'))
const hex = (bytes) => Buffer.from(bytes).toString('hex')
let count = 0
const each = (list, fn) => { assert.ok(list.length > 0); for (const v of list) { fn(v); count++ } }

const bip39 = load('bip39')
each(bip39.vectors, (v) => {
  assert.equal(entropyToMnemonic(Buffer.from(v.entropy, 'hex'), wordlist), v.mnemonic)
  assert.equal(hex(mnemonicToEntropy(v.mnemonic, wordlist)), v.entropy)
  assert.equal(hex(mnemonicToSeedSync(v.mnemonic, bip39.passphrase)), v.seed)
})
each(bip39.invalid, (v) => assert.equal(validateMnemonic(v.mnemonic, wordlist), false, v.mnemonic))

each(load('bip32').vectors, (v) => {
  const root = HDKey.fromMasterSeed(Buffer.from(v.seed, 'hex'))
  for (const c of v.chains) {
    const node = root.derive(c.path)
    assert.equal(node.privateExtendedKey, c.xprv)
    assert.equal(node.publicExtendedKey, c.xpub)
  }
})

each(load('accounts').vectors, (v) => {
  for (const a of v.accounts) {
    const w = HDNodeWallet.fromPhrase(v.mnemonic, undefined, a.path)
    assert.equal(w.privateKey, a.privateKey)
    assert.equal(w.address, a.address)
  }
})

const strict = (input) => {
  if (!/^0x[0-9a-fA-F]{40}$/.test(input) || /^0x0{40}$/.test(input)) throw new Error('invalid')
  return getAddress(input)
}
const addresses = load('addresses')
each(addresses.accept, (v) => assert.equal(strict(v.input), v.address))
each(addresses.reject, (v) => assert.throws(() => strict(v.input), undefined, v.input))

const txs = load('transactions')
const signer = new Wallet(txs.privateKey)
assert.equal(signer.address, txs.from)
const erc20 = new Interface(['function transfer(address to, uint256 amount) returns (bool)'])
each(txs.vectors, (v) => {
  const { gas, ...rest } = v.transaction
  const tx = Transaction.from({ type: 2, gasLimit: gas, ...rest })
  assert.equal(tx.unsignedSerialized, v.unsigned)
  assert.equal(tx.unsignedHash, v.signingHash)
  tx.signature = signer.signingKey.sign(tx.unsignedHash)
  assert.equal(tx.serialized, v.signed)
  assert.equal(tx.hash, v.hash)
  assert.equal(Transaction.from(v.signed).from, txs.from)
  if (rest.data !== '0x') assert.equal(erc20.encodeFunctionData('transfer', erc20.decodeFunctionData('transfer', rest.data)), rest.data)
})

// Another library reads them as well, so they are refused for what they do, and not because they are broken.
each(txs.refused, (v) => assert.equal(Transaction.from(v.unsigned).unsignedSerialized, v.unsigned, v.name))

const messages = load('messages')
assert.equal(messages.from, signer.address)
each(messages.vectors, (v) => assert.equal(signer.signMessageSync(getBytes(v.message)), v.signature, v.name))

const calls = load('calls')
assert.equal(calls.from, signer.address)
each(calls.vectors, (v) => {
  const tx = Transaction.from(v.unsigned)
  assert.equal(tx.unsignedSerialized, v.unsigned, v.name)
  tx.signature = signer.signingKey.sign(tx.unsignedHash)
  assert.equal(tx.serialized, v.signed, v.name)
  assert.equal(tx.hash, v.hash, v.name)
})
each(calls.refused, (v) => assert.equal(Transaction.from(v.unsigned).unsignedSerialized, v.unsigned, v.name))

const typed = load('typed-data')
assert.equal(typed.from, signer.address)
each(typed.vectors, (v) => {
  const { types: { EIP712Domain, ...types }, primaryType, domain, message } = JSON.parse(v.text)
  assert.deepEqual(EIP712Domain.map((f) => f.name), Object.keys(domain), v.name)
  assert.equal(TypedDataEncoder.getPrimaryType(types), primaryType, v.name)
  assert.equal(TypedDataEncoder.hash(domain, types, message), v.digest, v.name)
  assert.equal(signer.signingKey.sign(v.digest).serialized, v.signature, v.name)
})
// The hash that the standard itself gives for its example.
assert.equal(typed.vectors[0].digest, '0xbe609aee343fb3c4b28e1df9e632fca64fcfaede20f02e86244efddf30957bd2')
each(typed.refused, (v) => assert.equal(typeof JSON.parse(v.text).primaryType, 'string', v.name))

const units = (text, decimals) => {
  if (!/^(\d+\.?\d*|\.\d+)$/.test(text)) throw new Error('invalid')
  const [whole, part = ''] = text.split('.')
  if (part.length > decimals) throw new Error('too precise')
  return BigInt((whole || '0') + part.padEnd(decimals, '0')).toString()
}
const amounts = load('amounts')
each(amounts.accept, (v) => assert.equal(units(v.input, v.decimals), v.units))
each(amounts.reject, (v) => assert.throws(() => units(v.input, v.decimals), undefined, v.input))

await tron.verify(load('tron'), each)
await solana.verify(load('solana'), each)
for (const coin of ['bitcoin', 'litecoin']) await bitcoin.verify(load(coin), each, coin)
await dogecoin.verify(load('dogecoin'), each)
await xrp.verify(load('xrp'), each)
await sui.verify(load('sui'), each)
await ton.verify(load('ton'), each)
each(load('account-key').vectors, (v) => assert.deepEqual(v.depths, [...(v.address.startsWith('0x') ? v.address : id(v.address)).toLowerCase().slice(2, 9)].map((c) => '0123456789abcdef'.indexOf(c) % 5)))
console.log(`vectors: ${count} verified independently`)
