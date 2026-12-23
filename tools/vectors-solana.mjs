// Solana test vectors: made with Solana's own library, and verified with Trust Wallet Core and OpenSSL.
import assert from 'node:assert/strict'
import { createHmac, createPublicKey, verify as verifySignature } from 'node:crypto'
import { getSetComputeUnitLimitInstruction, getSetComputeUnitPriceInstruction } from '@solana-program/compute-budget'
import { getTransferSolInstruction } from '@solana-program/system'
import { findAssociatedTokenPda, getCreateAssociatedTokenIdempotentInstructionAsync, getTransferCheckedInstruction, TOKEN_PROGRAM_ADDRESS } from '@solana-program/token'
import {
  appendTransactionMessageInstructions, compileTransaction, createKeyPairFromPrivateKeyBytes, createNoopSigner, createTransactionMessage, getAddressFromPublicKey, getBase58Decoder, getBase58Encoder,
  getBase64EncodedWireTransaction, getProgramDerivedAddress, pipe, setTransactionMessageFeePayer, setTransactionMessageLifetimeUsingBlockhash, signTransaction,
} from '@solana/kit'
import { initWasm, TW } from '@trustwallet/wallet-core'
import { mnemonicToSeedSync } from '@scure/bip39'

const TOKEN_2022 = 'TokenzQdBNbLqP5VEhdkAS6EPFLC1PHnBqCXEpPxuEb'
const USDC = 'EPjFWdd5AufqSSqeM2qN1xzybapC8G4wEGGkZwyTDt1v'
const PYUSD = '2b1kV6DkPAnxd5ixfnxCpjxmKwqjjaYmCZfHsFu24GXo'
const BLOCKHASH = '8zFDGoVi7QpnA34ZXW9z7FEoSiQKtjHVbigLeAzz15FE'
const path = (index) => `m/44'/501'/${index}'/0'`
const hex = (bytes) => Buffer.from(bytes).toString('hex')

/** SLIP-0010 for Ed25519, written with nothing but HMAC. */
function secretAt(seed, indexes) {
  let node = createHmac('sha512', 'ed25519 seed').update(seed).digest()
  for (const index of indexes) {
    const number = Buffer.alloc(4); number.writeUInt32BE(index + 0x80000000)
    node = createHmac('sha512', node.subarray(32)).update(Buffer.concat([Buffer.alloc(1), node.subarray(0, 32), number])).digest()
  }
  return node.subarray(0, 32)
}

export async function generate(phrases) {
  const accounts = []
  for (const mnemonic of phrases) {
    const seed = mnemonicToSeedSync(mnemonic)
    accounts.push({ mnemonic, accounts: await Promise.all([0, 1, 2, 9].map(async (index) => {
      const secret = secretAt(seed, [44, 501, index, 0])
      const pair = await createKeyPairFromPrivateKeyBytes(secret)
      return { index, path: path(index), privateKey: '0x' + hex(secret), address: await getAddressFromPublicKey(pair.publicKey) }
    })) })
  }
  const [me, friend] = [accounts[0].accounts[0], accounts[1].accounts[0].address]
  const pair = await createKeyPairFromPrivateKeyBytes(Buffer.from(me.privateKey.slice(2), 'hex'))
  const low = getBase58Decoder().decode(Uint8Array.from({ length: 32 }, (_, i) => (i === 31 ? 9 : 0))) // leading zero bytes must survive
  const base = { owner: me.address, to: friend, asset: 'native', amount: '50000000', units: 1000, unitPrice: '50000', blockhash: BLOCKHASH }
  const cases = [
    ['SOL transfer', {}],
    ['one lamport', { amount: '1' }],
    ['largest amount', { amount: (2n ** 64n - 1n).toString(), unitPrice: '1000000' }],
    ['to the own address', { to: me.address }],
    ['recipient with leading zero bytes', { to: low }],
    ['USDC transfer', { asset: USDC, amount: '412500000', decimals: 6, units: 38211 }],
    ['USDC to the own address', { asset: USDC, amount: '1', to: me.address, decimals: 6, units: 38211 }],
    ['Token-2022 transfer', { asset: PYUSD, amount: '1000000', decimals: 6, program: TOKEN_2022, units: 200000, unitPrice: '0' }],
  ]
  const tokenAccounts = await Promise.all([[me.address, USDC, TOKEN_PROGRAM_ADDRESS], [friend, USDC, TOKEN_PROGRAM_ADDRESS], [friend, PYUSD, TOKEN_2022], [low, USDC, TOKEN_PROGRAM_ADDRESS]].map(async ([owner, mint, program]) => {
    const [account, bump] = await findAssociatedTokenPda({ owner, mint, tokenProgram: program })
    return { owner, mint, program, account, bump }
  }))
  const [metadata] = await getProgramDerivedAddress({ programAddress: 'metaqbxxUerdq28cj1RbAWkYQm3ybzjb6a8bt518x1s', seeds: ['metadata', ...['metaqbxxUerdq28cj1RbAWkYQm3ybzjb6a8bt518x1s', USDC].map((a) => getBase58Encoder().encode(a))] })
  const vectors = await Promise.all(cases.map(async ([name, change]) => {
    const t = { ...base, ...change }
    const signer = createNoopSigner(t.owner)
    const budget = [getSetComputeUnitLimitInstruction({ units: t.units }), getSetComputeUnitPriceInstruction({ microLamports: BigInt(t.unitPrice) })]
    let rest
    if (t.asset === 'native') rest = [getTransferSolInstruction({ source: signer, destination: t.to, amount: BigInt(t.amount) })]
    else {
      const tokenProgram = t.program ?? TOKEN_PROGRAM_ADDRESS
      const [[source], [destination]] = await Promise.all([t.owner, t.to].map((owner) => findAssociatedTokenPda({ owner, mint: t.asset, tokenProgram })))
      rest = [
        await getCreateAssociatedTokenIdempotentInstructionAsync({ payer: signer, owner: t.to, mint: t.asset, tokenProgram }),
        getTransferCheckedInstruction({ source, mint: t.asset, destination, authority: signer, amount: BigInt(t.amount), decimals: t.decimals }, { programAddress: tokenProgram }),
      ]
    }
    const message = pipe(createTransactionMessage({ version: 'legacy' }), (m) => setTransactionMessageFeePayer(t.owner, m), (m) => setTransactionMessageLifetimeUsingBlockhash({ blockhash: BLOCKHASH, lastValidBlockHeight: 1n }, m), (m) => appendTransactionMessageInstructions([...budget, ...rest], m))
    const compiled = compileTransaction(message)
    const signed = await signTransaction([pair], compiled)
    return { name, transaction: t, unsigned: '0x' + hex(compiled.messageBytes), signed: getBase64EncodedWireTransaction(signed), hash: getBase58Decoder().decode(signed.signatures[t.owner]) }
  }))
  const good = accounts[2].accounts[1].address
  return {
    about: 'Solana accounts, addresses and transactions. "unsigned" is the message, "signed" the transaction in base64, and "hash" the signature, which is also the ID. These phrases are public: never send funds to them.',
    accounts, tokenAccounts, metadata: { mint: USDC, account: metadata },
    addresses: {
      accept: [good, USDC, low].map((address) => ({ input: address, address })),
      reject: [
        { input: good.slice(0, -2), reason: 'length' }, { input: good + '11', reason: 'length' }, { input: '', reason: 'length' }, { input: '1'.repeat(31), reason: 'length' }, { input: 'z'.repeat(44), reason: 'length' },
        { input: good.slice(0, 5) + '0' + good.slice(6), reason: 'character' }, { input: good.slice(0, 5) + 'l' + good.slice(6), reason: 'character' }, { input: '0x70997970C51812dc3A010C7d01b50e0d17dc79C8', reason: 'character' },
        { input: 'TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t', reason: 'length' }, { input: '1'.repeat(32), reason: 'zero' },
      ],
      onCurve: [good, me.address], offCurve: [tokenAccounts[0].account, metadata],
    },
    vectors,
  }
}

export async function verify(file, each) {
  const core = await initWasm()
  const { HDWallet, CoinType, HexCoding, AnyAddress, SolanaAddress, TransactionDecoder } = core
  each(file.accounts, (v) => {
    const wallet = HDWallet.createWithMnemonic(v.mnemonic, '')
    for (const a of v.accounts) {
      const key = wallet.getKey(CoinType.solana, a.path)
      assert.equal(HexCoding.encode(key.data()), a.privateKey)
      assert.equal(core.CoinTypeExt.deriveAddress(CoinType.solana, key), a.address)
    }
  })
  each(file.tokenAccounts, (v) => { const a = SolanaAddress.createWithString(v.owner); assert.equal(v.program === TOKEN_2022 ? a.token2022Address(v.mint) : a.defaultTokenAddress(v.mint), v.account) })
  each(file.addresses.accept, (v) => assert.ok(AnyAddress.isValid(v.input, CoinType.solana)))
  each(file.addresses.reject, (v) => assert.ok(v.reason === 'zero' || !AnyAddress.isValid(v.input, CoinType.solana), v.input))
  each(file.vectors, (v) => {
    const t = v.transaction
    const { legacy } = TW.Solana.Proto.DecodingTransactionOutput.decode(TransactionDecoder.decode(CoinType.solana, Buffer.from(v.signed, 'base64'))).transaction
    assert.equal(legacy.recentBlockhash, t.blockhash)
    assert.equal(legacy.accountKeys[0], t.owner)
    const steps = legacy.instructions.map((i) => ({ program: legacy.accountKeys[i.programId], accounts: [...i.accounts].map((a) => legacy.accountKeys[a]), data: Buffer.from(i.programData) }))
    assert.equal(steps[0].data.readUInt32LE(1), t.units)
    assert.equal(steps[1].data.readBigUInt64LE(1).toString(), t.unitPrice)
    const last = steps.at(-1)
    if (t.asset === 'native') {
      assert.equal(steps.length, 3)
      assert.deepEqual([last.program, last.accounts, last.data.readUInt32LE(0), last.data.readBigUInt64LE(4).toString()], ['1'.repeat(32), [t.owner, t.to], 2, t.amount])
    } else {
      const program = t.program ?? 'TokenkegQfeZyiNwAJbNbGKPFXCWuBvf9Ss623VQ5DA'
      const box = (owner) => { const a = SolanaAddress.createWithString(owner); return t.program ? a.token2022Address(t.asset) : a.defaultTokenAddress(t.asset) }
      assert.deepEqual([steps[2].program, steps[2].accounts, [...steps[2].data]], ['ATokenGPvbdGVxr1b2hvZbsiqW5xWH25efTNsLJA8knL', [t.owner, box(t.to), t.to, t.asset, '1'.repeat(32), program], [1]])
      assert.deepEqual([last.program, last.accounts, last.data[0], last.data.readBigUInt64LE(1).toString(), last.data[9]], [program, [box(t.owner), t.asset, box(t.to), t.owner], 12, t.amount, t.decimals])
    }
    // Ed25519 has one signature for each key and message, so another implementation must agree.
    const key = createPublicKey({ key: Buffer.concat([Buffer.from('302a300506032b6570032100', 'hex'), Buffer.from(core.Base58.decodeNoCheck(t.owner))]), format: 'der', type: 'spki' })
    const signature = Buffer.from(core.Base58.decodeNoCheck(v.hash))
    assert.ok(verifySignature(null, Buffer.from(v.unsigned.slice(2), 'hex'), key, signature))
    assert.equal(Buffer.concat([Buffer.from([1]), signature, Buffer.from(v.unsigned.slice(2), 'hex')]).toString('base64'), v.signed)
  })
}
