// TRON test vectors: made with TronWeb, and verified with Trust Wallet Core, which shares no code with it.
import assert from 'node:assert/strict'
import { initWasm, TW } from '@trustwallet/wallet-core'
import { Interface } from 'ethers'
import { TronWeb, utils } from 'tronweb'
import { encodeFunctionData, erc20Abi } from 'viem'

const path = (index) => `m/44'/195'/0'/0/${index}`
const USDT = 'TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t'
/** A real block, so that the other library can compute its hash from the header. */
const BLOCK = {
  number: 89104417, hash: '00000000054fa021019f380af5255e2d925e3c69ff1ecbec2901e6c766d36166',
  header: { number: 89104417, version: 40, timestamp: 1797988212000, txTrieRoot: '7baf96906813515fb36c947e25a32ecacd3b6b3fca9e2d9d1f0251f01dc754d3', parentHash: '00000000054fa0201f459a641e44e78c4d9f2e022bf7a27881f13f4b6934b986', witnessAddress: '412a4d700c196a78f8ff7f0bf17d93fe6018396d2e' },
}
const TIME = 1797988212000
const hex41 = (address) => TronWeb.address.toHex(address)
const toEvm = (address) => '0x' + hex41(address).slice(2)

function build({ owner, to, asset, amount, feeLimit, timestamp, expiration }) {
  const [type, value] = asset === 'native'
    ? ['TransferContract', { owner_address: hex41(owner), to_address: hex41(to), amount: Number(amount) }]
    : ['TriggerSmartContract', { owner_address: hex41(owner), contract_address: hex41(asset), data: encodeFunctionData({ abi: erc20Abi, functionName: 'transfer', args: [toEvm(to), BigInt(amount)] }).slice(2) }]
  const raw = { contract: [{ type, parameter: { type_url: `type.googleapis.com/protocol.${type}`, value } }], ref_block_bytes: BLOCK.hash.slice(12, 16), ref_block_hash: BLOCK.hash.slice(16, 32), timestamp, expiration }
  if (BigInt(feeLimit)) raw.fee_limit = Number(feeLimit)
  const pb = utils.transaction.txJsonToPb({ visible: false, raw_data: raw })
  return { unsigned: utils.transaction.txPbToRawDataHex(pb).toLowerCase(), hash: utils.transaction.txPbToTxID(pb).replace(/^0x/, '') }
}

export function generate(phrases) {
  const accounts = phrases.map((mnemonic) => ({
    mnemonic,
    accounts: [0, 1, 2, 9].map((index) => { const a = TronWeb.fromMnemonic(mnemonic, path(index)); return { index, path: path(index), privateKey: a.privateKey, address: a.address } }),
  }))
  const [me, friend] = [accounts[0].accounts[0], accounts[1].accounts[0].address]
  const low = TronWeb.address.fromHex('41' + '01'.padStart(40, '0')) // leading zero bytes must survive
  const base = { owner: me.address, to: friend, asset: 'native', amount: '50000000', feeLimit: '0', timestamp: TIME, expiration: TIME + 600_000 }
  const cases = [
    ['TRX transfer', {}],
    ['one sun', { amount: '1' }],
    ['127 sun, one byte', { amount: '127' }],
    ['128 sun, two bytes', { amount: '128' }],
    ['large amount', { amount: '9007199254740991' }],
    ['recipient with leading zero bytes', { to: low }],
    ['USDT transfer', { asset: USDT, amount: '412500000', feeLimit: '14331350' }],
    ['USDT transfer of the largest amount', { asset: USDT, to: low, amount: (2n ** 256n - 1n).toString(), feeLimit: '500000000' }],
    ['other time', { timestamp: 1, expiration: 2 ** 45 }],
  ]
  const good = accounts[2].accounts[1].address
  return {
    about: 'TRON accounts, addresses and transactions. "unsigned" is the raw_data message, "hash" its SHA-256 and the transaction ID. These phrases are public: never send funds to them.',
    accounts,
    addresses: {
      accept: [good, USDT, low].map((address) => ({ input: address, address, evm: toEvm(address).toLowerCase() })),
      reject: [
        { input: good.slice(0, -1) + (good.endsWith('z') ? 'y' : 'z'), reason: 'checksum' },
        { input: good.slice(0, 10) + (good[10] === 'a' ? 'b' : 'a') + good.slice(11), reason: 'checksum' },
        { input: good.slice(0, -1), reason: 'short' }, { input: good + '1', reason: 'long' },
        { input: good.slice(0, 5) + '0' + good.slice(6), reason: 'character' }, { input: good.slice(0, 5) + 'l' + good.slice(6), reason: 'character' },
        { input: toEvm(good), reason: 'prefix' }, { input: hex41(good), reason: 'prefix' }, { input: '', reason: 'prefix' },
        { input: 'T9yD14Nj9j7xAB4dbGeiX9h8unkKHxuWwb', reason: 'zero' },
      ],
    },
    privateKey: me.privateKey,
    block: BLOCK,
    vectors: cases.map(([name, change]) => {
      const transaction = { ...base, ...change }
      const { unsigned, hash } = build(transaction)
      const { signature: [signature] } = utils.crypto.signTransaction(me.privateKey.slice(2), { txID: hash })
      return { name, transaction, unsigned: '0x' + unsigned.replace(/^0x/, ''), hash, signature: '0x' + signature.replace(/^0x/, '').toLowerCase() }
    }),
  }
}

export async function verify(file, each) {
  const core = await initWasm()
  const { HDWallet, CoinType, HexCoding, AnyAddress, AnySigner } = core
  each(file.accounts, (v) => {
    const wallet = HDWallet.createWithMnemonic(v.mnemonic, '')
    for (const a of v.accounts) {
      const key = wallet.getKey(CoinType.tron, a.path)
      assert.equal(HexCoding.encode(key.data()), a.privateKey)
      assert.equal(CoinType.tron && core.CoinTypeExt.deriveAddress(CoinType.tron, key), a.address)
    }
  })
  const valid = (input) => AnyAddress.isValid(input, CoinType.tron) && input !== 'T9yD14Nj9j7xAB4dbGeiX9h8unkKHxuWwb'
  each(file.addresses.accept, (v) => { assert.ok(valid(v.input)); assert.equal(HexCoding.encode(core.Base58.decode(v.address)).slice(-40), v.evm.slice(2)) })
  each(file.addresses.reject, (v) => assert.ok(!valid(v.input), v.input))
  const bytes = (text) => Buffer.from(text, 'hex')
  const erc20 = new Interface(['function transfer(address to, uint256 amount)'])
  const { txTrieRoot, parentHash, witnessAddress, ...header } = file.block.header
  const blockHeader = { ...header, txTrieRoot: bytes(txTrieRoot), parentHash: bytes(parentHash), witnessAddress: bytes(witnessAddress) }
  each(file.vectors, (v) => {
    const { owner, to, asset, amount, feeLimit, timestamp, expiration } = v.transaction
    const message = asset === 'native'
      ? { transfer: { ownerAddress: owner, toAddress: to, amount: Number(amount) } }
      // Wallet Core's own token transfer keeps the prefix 41 inside the address argument. Contracts ignore it, and TronWeb leaves it out.
      : { triggerSmartContract: { ownerAddress: owner, contractAddress: asset, callValue: 0, data: bytes(erc20.encodeFunctionData('transfer', ['0x' + Buffer.from(core.Base58.decode(to)).toString('hex').slice(-40), amount]).slice(2)) } }
    const input = TW.Tron.Proto.SigningInput.encode({ transaction: { ...message, timestamp, expiration, feeLimit: Number(feeLimit), blockHeader }, privateKey: HexCoding.decode(file.privateKey) }).finish()
    const output = TW.Tron.Proto.SigningOutput.decode(AnySigner.sign(input, CoinType.tron))
    assert.equal(output.errorMessage, '')
    // The ID is the hash of all bytes, so equal IDs mean equal transactions.
    assert.equal(Buffer.from(output.id).toString('hex'), v.hash, v.name)
    assert.equal(HexCoding.encode(core.Hash.sha256(HexCoding.decode(v.unsigned))).slice(2), v.hash)
    const signature = Buffer.from(output.signature)
    if (signature[64] < 27) signature[64] += 27 // nodes accept both forms
    assert.equal('0x' + signature.toString('hex'), v.signature)
  })
}
