// XRP Ledger test vectors: made with xrpl.js, and verified with Trust Wallet Core and OpenSSL.
import assert from 'node:assert/strict'
import { createHash, createPublicKey, verify as verifySignature } from 'node:crypto'
import { HDKey } from '@scure/bip32'
import { mnemonicToSeedSync } from '@scure/bip39'
import { initWasm, TW } from '@trustwallet/wallet-core'
import { classicAddressToXAddress, decode, deriveAddress, encode, hashes, Wallet } from 'xrpl'

const SPEC = 'abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon about'
const TYPES = { xrp: 144, 'xrp-testnet': 1 }
const hex = (bytes) => Buffer.from(bytes).toString('hex').toUpperCase()
const walletOf = (mnemonic, type, account) => {
  const node = HDKey.fromMasterSeed(mnemonicToSeedSync(mnemonic)).derive(`m/44'/${type}'/${account}'/0/0`)
  return new Wallet(hex(node.publicKey), `00${hex(node.privateKey)}`)
}
/** The bytes without the public key and the signature, which the wallet adds when it signs. */
const bare = (tx) => encode(tx).toLowerCase()

export function generate(phrases) {
  const accounts = [SPEC, ...phrases].flatMap((mnemonic) => Object.entries(TYPES).map(([family, type]) => ({
    family, mnemonic, accounts: [0, 1, 9].map((index) => ({ index, path: `m/44'/${type}'/${index}'/0/0`, address: walletOf(mnemonic, type, index).classicAddress })),
  })))
  const wallet = walletOf(phrases[0], 144, 0)
  const friend = walletOf(phrases[1], 144, 0).classicAddress
  const cases = [
    ['one XRP', friend, '1000000', { Sequence: 109_000_001, LastLedgerSequence: 109_181_969 }],
    ['with a destination tag', friend, '25500000', { DestinationTag: 109_722_468, Sequence: 7, LastLedgerSequence: 109_181_969 }],
    ['the tag zero', 'rEb8TK3gBgk5auZkwc6sHnwrGVJH8DuaLh', '1', { DestinationTag: 0, Sequence: 1, LastLedgerSequence: 151 }],
    ['the largest numbers', friend, '100000000000000000', { DestinationTag: 4_294_967_295, Sequence: 4_294_967_295, LastLedgerSequence: 4_294_967_295, Fee: '1000000' }],
  ]
  const transactions = cases.map(([name, Destination, Amount, more]) => {
    const tx = { TransactionType: 'Payment', Flags: 0x80000000, Account: wallet.classicAddress, Destination, Amount, Fee: '15', ...more }
    const signed = wallet.sign(tx)
    assert.equal(hashes.hashSignedTx(signed.tx_blob), signed.hash)
    return { name, to: Destination, amount: Amount, fee: tx.Fee, sequence: tx.Sequence, last: tx.LastLedgerSequence, tag: tx.DestinationTag ?? null, unsigned: bare(tx), signed: signed.tx_blob, hash: signed.hash }
  })
  const good = accounts[0].accounts[0].address
  const long = (tag, testnet = false) => classicAddressToXAddress(good, tag, testnet)
  const swap = (address, at, by) => address.slice(0, at) + by + address.slice(at + 1)
  // Other kinds of transactions, and payments with parts that this wallet would never write.
  const base = { TransactionType: 'Payment', Flags: 0x80000000, Account: wallet.classicAddress, Destination: friend, Amount: '5', Fee: '15', Sequence: 1, LastLedgerSequence: 9 }
  const refused = [
    ['no last ledger', { ...base, LastLedgerSequence: undefined }], ['a partial payment', { ...base, Flags: 0x80020000 }], ['a token', { ...base, Amount: { currency: 'USD', issuer: friend, value: '5' } }],
    ['another kind', { TransactionType: 'AccountDelete', Flags: 0x80000000, Account: wallet.classicAddress, Destination: friend, Fee: '15', Sequence: 1, LastLedgerSequence: 9 }],
    ['a memo', { ...base, Memos: [{ Memo: { MemoData: 'AB' } }] }], ['a source tag', { ...base, SourceTag: 1 }],
  ].map(([name, tx]) => ({ name, unsigned: bare(JSON.parse(JSON.stringify(tx))) }))
  return {
    about: 'XRP Ledger accounts, addresses and payments. "unsigned" are the bytes without the public key and the signature, which are added when the wallet signs. These phrases are public: never send funds to them.',
    source: 'https://xrpl.org/docs/references/protocol/binary-format and https://github.com/XRPLF/XRPL-Standards/tree/master/XLS-0005-x-addresses',
    accounts,
    addresses: {
      accept: [{ input: good, address: good }, { input: 'rHb9CJAWyB4rj91VRWn96DkukG4bwdtyTh', address: 'rHb9CJAWyB4rj91VRWn96DkukG4bwdtyTh' }, { input: long(false), address: good }, { input: long(0), address: good, tag: '0' }, { input: long(4294967295), address: good, tag: '4294967295' }],
      reject: [
        { input: swap(good, 10, good[10] === 'x' ? 'y' : 'x'), reason: 'checksum' }, { input: good.slice(0, -1), reason: 'checksum' }, { input: swap(good, 5, '0'), reason: 'character' }, { input: good.slice(0, 20), reason: 'length' },
        { input: swap(long(5), 20, long(5)[20] === 'x' ? 'y' : 'x'), reason: 'checksum' }, { input: long(5).slice(0, -1), reason: 'length' }, { input: long(5, true), reason: 'prefix' },
        // Nobody has the keys of these two.
        { input: 'rrrrrrrrrrrrrrrrrrrrrhoLvTp', reason: 'zero' }, { input: 'rrrrrrrrrrrrrrrrrrrrBZbvji', reason: 'zero' },
        { input: '1BvBMSEYstWetqTFn5Au4m4GFg7xJaNVN2', reason: 'prefix' }, { input: '0x70997970C51812dc3A010C7d01b50e0d17dc79C8', reason: 'prefix' }, { input: '', reason: 'prefix' },
      ],
    },
    wallet: phrases[0], transactions, refused,
  }
}

export async function verify(file, each) {
  const core = await initWasm()
  const { HDWallet, CoinType, AnyAddress, AnySigner, HexCoding } = core
  const key = (mnemonic, path) => HDWallet.createWithMnemonic(mnemonic, '').getKey(CoinType.xrp, path)
  each(file.accounts.filter((a) => a.family === 'xrp'), (v) => {
    // The first account is the address that Trust Wallet itself shows.
    assert.equal(HDWallet.createWithMnemonic(v.mnemonic, '').getAddressForCoin(CoinType.xrp), v.accounts[0].address)
    for (const a of v.accounts) assert.equal(AnyAddress.createWithPublicKey(key(v.mnemonic, a.path).getPublicKeySecp256k1(true), CoinType.xrp).description(), a.address)
  })
  each(file.accounts.filter((a) => a.family === 'xrp-testnet'), (v) => { for (const a of v.accounts) assert.equal(deriveAddress(HexCoding.encode(key(v.mnemonic, a.path).getPublicKeySecp256k1(true).data()).slice(2)), a.address) })
  each(file.addresses.accept, (v) => assert.ok(AnyAddress.isValid(v.input, CoinType.xrp), v.input))
  each(file.addresses.reject.filter((v) => v.reason !== 'zero'), (v) => assert.ok(!AnyAddress.isValid(v.input, CoinType.xrp), v.input))
  const signer = key(file.wallet, "m/44'/144'/0'/0/0")
  const point = Buffer.from(HexCoding.encode(signer.getPublicKeySecp256k1(true).uncompressed().data()).slice(2), 'hex')
  const pem = createPublicKey({ key: Buffer.concat([Buffer.from('3056301006072a8648ce3d020106052b8104000a034200', 'hex'), point]), format: 'der', type: 'spki' })
  each(file.transactions, (v) => {
    const p = decode(v.signed)
    assert.deepEqual([p.Destination, p.Amount, p.Fee, p.Sequence, p.LastLedgerSequence, p.DestinationTag ?? null], [v.to, v.amount, v.fee, v.sequence, v.last, v.tag])
    // The signature covers the same fields without itself, after four bytes that name its purpose. The hash is the first half of SHA-512.
    const { TxnSignature, ...rest } = p
    const half = (prefix, body) => createHash('sha512').update(Buffer.concat([Buffer.from(prefix, 'hex'), Buffer.from(body, 'hex')])).digest().subarray(0, 32)
    const digest = half('53545800', encode(rest))
    assert.equal(half('54584e00', v.signed).toString('hex').toUpperCase(), v.hash)
    // OpenSSL hashes by itself, so the digest is checked with Trust Wallet Core, which takes it as it is.
    assert.ok(signer.getPublicKeySecp256k1(true).verifyAsDER(Buffer.from(TxnSignature, 'hex'), digest), v.name)
    assert.ok(pem.asymmetricKeyType === 'ec' && !verifySignature('sha256', digest, pem, Buffer.from(TxnSignature, 'hex')))
    const input = TW.Ripple.Proto.SigningInput.encode({ fee: Number(v.fee), sequence: v.sequence, lastLedgerSequence: v.last, account: p.Account, flags: 0x80000000, privateKey: signer.data(), opPayment: { amount: Number(v.amount), destination: v.to, ...(v.tag === null ? {} : { destinationTag: v.tag }) } }).finish()
    const made = TW.Ripple.Proto.SigningOutput.decode(AnySigner.sign(input, CoinType.xrp))
    assert.equal(made.errorMessage, '')
    // Trust Wallet Core has no way to give the tag zero.
    if (v.tag !== 0) assert.equal(Buffer.from(made.encoded).toString('hex').toUpperCase(), v.signed, v.name)
  })
}
