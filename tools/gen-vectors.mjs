// Generates the shared test vectors with viem. With --check it only confirms that the committed files are up to date.
import { createHash, hkdfSync } from 'node:crypto'
import { readFileSync, writeFileSync } from 'node:fs'
import { entropyToMnemonic } from '@scure/bip39'
import { wordlist } from '@scure/bip39/wordlists/english.js'
import { encodeFunctionData, erc20Abi, erc721Abi, getAddress, hashTypedData, keccak256, parseAbi, parseTransaction, serializeTransaction, stringToHex } from 'viem'
import { mnemonicToAccount } from 'viem/accounts'
import * as bitcoin from './vectors-bitcoin.mjs'
import * as dogecoin from './vectors-dogecoin.mjs'
import * as sui from './vectors-sui.mjs'
import * as xrp from './vectors-xrp.mjs'
import * as solana from './vectors-solana.mjs'
import * as ton from './vectors-ton.mjs'
import * as tron from './vectors-tron.mjs'

const dir = new URL('../shared/test-vectors/', import.meta.url)
const check = process.argv.includes('--check')
let stale = 0

function save(name, value) {
  const text = JSON.stringify(value, (_, v) => (typeof v === 'bigint' ? v.toString() : v), 2) + '\n'
  const file = new URL(name, dir)
  if (!check) return writeFileSync(file, text)
  if (readFileSync(file, 'utf8') !== text) { stale++; console.error(`stale: ${name}`) }
}

const hex = (bytes) => '0x' + Buffer.from(bytes).toString('hex')
const PHRASES = [
  'test test test test test test test test test test test junk',
  'legal winner thank year wave sausage worth useful legal winner thank yellow',
  'letter advice cage absurd amount doctor acoustic avoid letter advice cage absurd amount doctor acoustic avoid letter advice cage absurd amount doctor acoustic bless',
]
const account = (phrase, addressIndex) => mnemonicToAccount(phrase, { addressIndex })

save('accounts.json', {
  about: "Accounts derived at m/44'/60'/0'/0/index without a BIP-39 passphrase. These phrases are public: never send funds to them.",
  vectors: PHRASES.map((mnemonic) => ({
    mnemonic,
    accounts: [0, 1, 2, 9].map((index) => {
      const a = account(mnemonic, index)
      return { index, path: `m/44'/60'/0'/0/${index}`, privateKey: hex(a.getHdKey().privateKey), address: a.address }
    }),
  })),
})

// A wallet that is made from a passkey. OpenSSL computes the expected keys, neither of the libraries that the apps use.
const sha256 = (data) => createHash('sha256').update(data).digest()
const authenticator = (site, flags) => hex(Buffer.concat([sha256(site), Buffer.from([flags]), Buffer.alloc(4)]))
save('passkey.json', {
  about: 'Wallets made from the secret of a passkey (its PRF output) and its user handle with HKDF-SHA256. These phrases are public: never send funds to them.',
  source: 'https://www.rfc-editor.org/rfc/rfc5869, https://www.w3.org/TR/webauthn-3/#sctn-authenticator-data',
  prfInput: 'kuncira/1/wallet',
  vectors: [1, 2, 3].map((n) => {
    const secret = sha256(`kuncira passkey test secret ${n}`)
    const handle = Buffer.concat([sha256(`kuncira passkey test handle ${n}a`), sha256(`kuncira passkey test handle ${n}b`)])
    const derive = (info, length) => Buffer.from(hkdfSync('sha256', secret, handle, info, length))
    return { secret: hex(secret), handle: hex(handle), mnemonic: entropyToMnemonic(derive('kuncira/1/phrase', 16), wordlist), vaultKey: hex(derive('kuncira/1/vault', 32)) }
  }),
  // Bit 0: the user was there. Bit 2: checked by fingerprint or screen lock. Bit 3: can be backed up. Bit 4: is backed up.
  site: 'app.kuncira.kevincode.space',
  authenticatorData: [
    { data: authenticator('app.kuncira.kevincode.space', 0b11101), backup: 'cloud' },
    { data: authenticator('app.kuncira.kevincode.space', 0b01101), backup: 'pending' },
    { data: authenticator('app.kuncira.kevincode.space', 0b00101), backup: 'device' },
    { data: authenticator('app.kuncira.kevincode.space', 0b11001), backup: null, why: 'nobody was checked' },
    { data: authenticator('app.kuncira.kevincode.space', 0b10101), backup: null, why: 'backed up, but cannot be backed up' },
    { data: authenticator('kuncira.example', 0b11101), backup: null, why: 'another site' },
    { data: authenticator('app.kuncira.kevincode.space', 0b11101).slice(0, -2), backup: null, why: 'too short' },
  ],
})

const mixed = ['0x5aAeb6053F3E94C9b9A09f33669435E7Ef1BeAed', '0xfB6916095ca1df60bB79Ce92cE3Ea74c37c5d359', '0xdbF03B407c01E7cD3CBea99509d93f8DDDC8C6FB', '0xD1220A0cf47c7B9Be7A2E6BA89F429762e7b9aDb']
save('addresses.json', {
  about: 'EIP-55 checksum rules. "accept" lists what a user may paste and the form the app must show. "reject" must never reach the confirmation screen.',
  source: 'https://eips.ethereum.org/EIPS/eip-55 (CC0)',
  accept: [
    ...mixed.map((a) => ({ input: a, address: a })),
    ...mixed.slice(0, 2).map((a) => ({ input: a.toLowerCase(), address: a })),
    { input: '0x52908400098527886E0F7030069857D2E4169EE7', address: getAddress('0x52908400098527886e0f7030069857d2e4169ee7') },
    { input: '0x0000000000000000000000000000000000000001', address: '0x0000000000000000000000000000000000000001' },
  ],
  reject: [
    { input: mixed[0].replace('5aA', '5AA'), reason: 'checksum' },
    { input: mixed[1].slice(0, -1), reason: 'length' },
    { input: mixed[1] + '0', reason: 'length' },
    { input: mixed[1].slice(2), reason: 'prefix' },
    { input: mixed[1].slice(0, -1) + 'g', reason: 'character' },
    { input: '0x0000000000000000000000000000000000000000', reason: 'zero address' },
    { input: '', reason: 'length' },
  ],
})

const from = account(PHRASES[0], 0)
const TO = getAddress('0x70997970c51812dc3a010c7d01b50e0d17dc79c8')
const LOW = '0x0000000000000000000000000000000000000001' // leading zero bytes must survive RLP
const USDC = '0x833589fCD6eDb6E08f4c7C32D4f71b54bdA02913'
const transfer = (to, amount) => encodeFunctionData({ abi: erc20Abi, functionName: 'transfer', args: [to, amount] })
const base = { type: 'eip1559', chainId: 8453, nonce: 7, to: TO, value: 50000000000000000n, data: '0x', gas: 21000n, maxFeePerGas: 1500000000n, maxPriorityFeePerGas: 1000000n }

// RLP drops leading zeros in r and s. Find nonces that produce them, because naive encoders fail only then.
async function nonceWhere(test) {
  for (let nonce = 0; nonce < 20000; nonce++) {
    const tx = parseTransaction(await from.signTransaction({ ...base, nonce }))
    if (test(tx)) return nonce
  }
  throw new Error('no nonce found')
}
const CASES = [
  ['native transfer', {}],
  ['first transaction: nonce 0', { nonce: 0 }],
  ['nonce 127, one byte in RLP', { nonce: 127 }],
  ['nonce 128, needs a length prefix', { nonce: 128 }],
  ['zero priority fee', { maxPriorityFeePerGas: 0n }],
  ['one wei', { value: 1n }],
  ['value above 64 bits', { chainId: 1, value: 123456789012345678901234567890n, maxFeePerGas: 250000000000n, maxPriorityFeePerGas: 3000000000n }],
  ['recipient with leading zero bytes', { to: LOW }],
  ['ERC-20 transfer', { to: USDC, value: 0n, gas: 65000n, data: transfer(TO, 412500000n) }],
  ['ERC-20 transfer of the largest amount', { to: USDC, value: 0n, gas: 65000n, data: transfer(LOW, 2n ** 256n - 1n) }],
  ['Sepolia, chain ID above 16 bits', { chainId: 11155111 }],
  ['BNB Chain', { chainId: 56, maxFeePerGas: 1000000000n, maxPriorityFeePerGas: 1000000000n }],
  ['signature r starts with a zero byte', { nonce: await nonceWhere((t) => t.r.length < 66 || t.r.startsWith('0x00')) }],
  ['signature s starts with a zero byte', { nonce: await nonceWhere((t) => t.s.length < 66 || t.s.startsWith('0x00')) }],
]
const token = (functionName, args) => ({ to: USDC, gas: 65000n, data: encodeFunctionData({ abi: erc20Abi, functionName, args }) })
const REFUSED = [
  ['permission to take a token', token('approve', [TO, 2n ** 256n - 1n])],
  ['taking a token from somebody', token('transferFrom', [from.address, TO, 1n])],
  ['a call that is unknown', { to: USDC, data: '0xdeadbeef' }],
  ['a token transfer that also sends ether', { ...token('transfer', [TO, 1n]), value: 1n }],
  ['a token transfer with something behind it', { to: USDC, gas: 65000n, data: `${transfer(TO, 1n)}00` }],
  ['a new contract', { to: undefined, data: '0x6000' }],
  ['an access list', { value: 1n, accessList: [{ address: USDC, storageKeys: [] }] }],
]
const MESSAGES = [
  ['a short text', 'Hello from Kuncira'],
  ['nothing', '0x'],
  ['letters and pictures beyond ASCII', 'Selamat datang, 🔑 kunci Anda'],
  ['a login', 'app.example.com wants you to sign in with your Ethereum account:\n0xf39Fd6e51aad88F6F4ce6aB8827279cffFb92266\n\nURI: https://app.example.com\nVersion: 1\nChain ID: 1\nNonce: 4f1c2b7a9d3e5f60\nIssued At: 2026-12-24T00:00:00.000Z'],
  ['bytes that are no text', '0x00ff80fe'],
  ['bytes that look like a transaction', serializeTransaction({ ...base })],
  ['a hash, which stays a message', keccak256('0x01')],
]
save('transactions.json', {
  about: 'EIP-1559 transactions signed with RFC 6979 nonces and low s. Every byte must match on web and Android. Amounts are decimal strings in base units.',
  privateKey: hex(from.getHdKey().privateKey),
  from: from.address,
  vectors: await Promise.all(CASES.map(async ([name, change]) => {
    const { type, ...tx } = { ...base, ...change }
    const unsigned = serializeTransaction({ type, ...tx })
    const signed = await from.signTransaction({ type, ...tx })
    const { r, s, yParity } = parseTransaction(signed)
    return { name, transaction: tx, unsigned, signingHash: keccak256(unsigned), r, s, yParity, signed, hash: keccak256(signed) }
  })),
  // Well-formed transactions that do something else. The vault must never sign them.
  refused: REFUSED.map(([name, change]) => ({ name, unsigned: serializeTransaction({ ...base, value: 0n, ...change }) })),
})

save('messages.json', {
  about: 'Messages that an app asks to sign (EIP-191, "personal_sign"), with the first account of transactions.json. The message is given in hex, as it is signed.',
  from: from.address,
  vectors: await Promise.all(MESSAGES.map(async ([name, text]) => {
    const message = text.startsWith('0x') ? text : stringToHex(text)
    return { name, message, signature: await from.signMessage({ message: { raw: message } }) }
  })),
})

// Calls of contracts have a door of their own in the vault, which refuses transfers.
const swap = encodeFunctionData({ abi: parseAbi(['function swap(address give, uint256 amount, address take, uint256 back)']), functionName: 'swap', args: [USDC, 20000000n, TO, 1n] })
const CALLS = [
  ['permission to take an amount of a token', token('approve', [TO, 50000000n])],
  ['permission without a limit', token('approve', [TO, 2n ** 256n - 1n])],
  ['permission taken back', token('approve', [TO, 0n])],
  ['permission for all NFTs', { to: USDC, data: encodeFunctionData({ abi: erc721Abi, functionName: 'setApprovalForAll', args: [TO, true] }) }],
  ['an exchange', { to: TO, gas: 250000n, data: swap }],
  ['a call that also pays', { to: TO, value: 1n, data: '0xd0e30db0' }],
  ['more data than a length of one byte can tell', { to: TO, gas: 900000n, data: `0x12345678${'ab'.repeat(400)}` }],
]
const NO_CALLS = [
  ['a plain transfer', { value: 1n }],
  ['a token transfer', token('transfer', [TO, 1n])],
  ['a token transfer with something behind it', { to: USDC, data: `${transfer(TO, 1n)}00` }],
  ['too little data for a function', { to: USDC, data: '0x095ea7' }],
  ['a permission with something behind it', { to: USDC, data: `${token('approve', [TO, 1n]).data}00` }],
  ['a permission that also pays', { ...token('approve', [TO, 1n]), value: 1n }],
  ['a new contract', { to: undefined, data: '0x60006000' }],
  ['an access list', { data: '0xd0e30db0', accessList: [{ address: USDC, storageKeys: [] }] }],
]
save('calls.json', {
  about: 'Calls of contracts that an app asks for, with the first account of transactions.json. Transfers and unclear data are in "refused", and must not be signed as a call.',
  from: from.address,
  vectors: await Promise.all(CALLS.map(async ([name, change]) => {
    const tx = { ...base, value: 0n, gas: 65000n, ...change }
    const signed = await from.signTransaction(tx)
    return { name, unsigned: serializeTransaction(tx), signed, hash: keccak256(signed) }
  })),
  refused: NO_CALLS.map(([name, change]) => ({ name, unsigned: serializeTransaction({ ...base, value: 0n, gas: 65000n, ...change }) })),
})

// Structured data. The text has one fixed form: first the types that the message uses, in the order in which they appear, then the domain, and every number as a text.
const DOMAIN = [['name', 'string'], ['version', 'string'], ['chainId', 'uint256'], ['verifyingContract', 'address'], ['salt', 'bytes32']].map(([name, type]) => ({ name, type }))
const typed = (types, primaryType, domain, message) => ({ types: { ...types, EIP712Domain: DOMAIN.filter((f) => f.name in domain) }, primaryType, domain, message })
const field = (text) => text.split(', ').map((f) => { const [type, name] = f.split(' '); return { name, type } })
const mail = typed({ Mail: field('Person from, Person to, string contents'), Person: field('string name, address wallet') }, 'Mail',
  { name: 'Ether Mail', version: '1', chainId: '1', verifyingContract: '0xCcCCccccCCCCcCCCCCCcCcCccCcCCCcCcccccccC' },
  { from: { name: 'Cow', wallet: '0xCD2a3d9F938E13CD947Ec05AbC7FE734Df8DD826' }, to: { name: 'Bob', wallet: '0xbBbBBBBbbBBBbbbBbbBbbbbBBbBbbbbBbBbbBBbB' }, contents: 'Hello, Bob!' })
const PERMIT = { Permit: field('address owner, address spender, uint256 value, uint256 nonce, uint256 deadline') }
const usdc = { name: 'USD Coin', version: '2', chainId: '8453', verifyingContract: USDC }
const permit = typed(PERMIT, 'Permit', usdc, { owner: from.address, spender: TO, value: '50000000', nonce: '0', deadline: '1893456000' })
const permit2 = typed({ PermitSingle: field('PermitDetails details, address spender, uint256 sigDeadline'), PermitDetails: field('address token, uint160 amount, uint48 expiration, uint48 nonce') }, 'PermitSingle',
  { name: 'Permit2', chainId: '1', verifyingContract: '0x000000000022D473030F116dDEE9F6B43aC78BA3' },
  { details: { token: USDC, amount: (2n ** 160n - 1n).toString(), expiration: '1893456000', nonce: '0' }, spender: TO, sigDeadline: '1893456000' })
const everything = typed({ All: field('Part[] parts, uint8[2][] pairs, int8 below, bool yes, bytes some, bytes4 four, string text, address nobody'), Part: field('uint256 most') }, 'All', { name: 'All', salt: `0x${'5a'.repeat(32)}` },
  { parts: [{ most: (2n ** 256n - 1n).toString() }, { most: '0' }], pairs: [['1', '2'], ['3', '255']], below: '-128', yes: true, some: '0x', four: '0x12345678', text: 'kunci 🔑 "\n', nobody: '0x0000000000000000000000000000000000000000' })
const TYPED = [['the example of EIP-712', mail], ['permission to take a token (EIP-2612)', permit], ['permission without a limit through Permit2', permit2], ['every kind of value', everything]]
const change = (data, edit) => { const copy = structuredClone(data); edit(copy); return JSON.stringify(copy) }
const NO_TYPED = [
  ['a number that does not fit', change(permit2, (d) => { d.message.details.expiration = (2n ** 48n).toString() })],
  ['a number below zero', change(permit, (d) => { d.message.value = '-1' })],
  ['a number that is no text', change(permit, (d) => { d.message.value = 50000000 })],
  ['a number in hex', change(permit, (d) => { d.message.value = '0x2faf080' })],
  ['a field that is not signed', change(permit, (d) => { d.message.value2 = '1' })],
  ['a field that is missing', change(permit, (d) => { delete d.message.spender })],
  ['a type that is missing', change(mail, (d) => { delete d.types.Person })],
  ['a type that is not used', change(permit, (d) => { d.types = { Other: field('string a'), ...d.types } })],
  ['two fields with one name', change(permit, (d) => { d.types.Permit[2].name = 'nonce'; delete d.message.value })],
  ['a list of another length', change(everything, (d) => { d.message.pairs[0].push('3') })],
  ['bytes of another length', change(everything, (d) => { d.message.four = '0x123456' })],
  ['a short name of a type', change(permit, (d) => { d.types.Permit[2].type = 'uint' })],
  ['half of a character', change(mail, (d) => { d.message.contents = '\ud83d' })],
  ['an address without its checksum', change(permit, (d) => { d.message.spender = TO.toLowerCase() })],
  ['a domain that is not signed as it says', change(permit, (d) => { d.types.EIP712Domain = d.types.EIP712Domain.filter((f) => f.name !== 'chainId') })],
  ['another kind of domain', change(permit, (d) => { d.types.EIP712Domain.push({ name: 'network', type: 'string' }); d.domain.network = 'Base' })],
  ['nothing but a domain', change(permit, (d) => { d.primaryType = 'EIP712Domain' })],
]
save('typed-data.json', {
  about: 'Structured data that an app asks to sign (EIP-712, "eth_signTypedData_v4"), with the first account of transactions.json. "text" is exactly what the vault gets. It must refuse everything in "refused", also where only the form is different.',
  source: 'https://eips.ethereum.org/EIPS/eip-712 (CC0)',
  from: from.address,
  vectors: await Promise.all(TYPED.map(async ([name, data]) => ({ name, text: JSON.stringify(data), digest: hashTypedData(data), signature: await from.signTypedData(data) }))),
  refused: NO_TYPED.map(([name, text]) => ({ name, text })),
})

save('amounts.json', {
  about: 'Text typed by a user to base units. The decimal separator is already normalised to a dot. Anything invalid is rejected, never rounded.',
  accept: [
    ['0.05', 18, '50000000000000000'], ['1', 18, '1000000000000000000'], ['412.5', 6, '412500000'], ['412.500000', 6, '412500000'], ['0.000001', 6, '1'], ['.5', 6, '500000'], ['5.', 6, '5000000'],
    ['0', 18, '0'], ['007', 0, '7'], ['0.000000000000000001', 18, '1'], ['123456789012.345678901234567890', 18, '123456789012345678901234567890'],
  ].map(([input, decimals, units]) => ({ input, decimals, units })),
  reject: [['0.0000001', 6], ['1.5', 0], ['', 18], ['.', 18], ['-1', 18], ['+1', 18], ['1e3', 18], ['1,5', 18], ['1 000', 18], ['0x10', 18], ['1.2.3', 18], ['NaN', 18], ['١', 18]].map(([input, decimals]) => ({ input, decimals })),
})

save('tron.json', tron.generate(PHRASES))
save('solana.json', await solana.generate(PHRASES))
for (const coin of ['bitcoin', 'litecoin']) save(`${coin}.json`, bitcoin.generate(PHRASES, coin))
save('dogecoin.json', dogecoin.generate(PHRASES))
save('xrp.json', xrp.generate(PHRASES))
save('sui.json', await sui.generate(PHRASES))
save('ton.json', await ton.generate(PHRASES))

const keyOwners = [...PHRASES.map((p) => account(p, 0).address), LOW, '0xFFfFfFffFFfffFFfFFfFFFFFffFFFffffFfFFFfF']
save('account-key.json', {
  about: 'Tooth depths of the account key drawing. Depth i is hex digit i of the address modulo 5. Addresses without 0x are hashed first, with Keccak-256. See docs/account-key.md.',
  vectors: [...keyOwners, 'TR7NHqjeKQxGTCi8q8ZY4pL8otSzgjLj6t', 'TWer2Ygk5TEheHp3TPuYeqxmB6SsGZmaL6'].map((address) => ({ address, depths: [...(address.startsWith('0x') ? address : keccak256(stringToHex(address))).slice(2, 9)].map((c) => parseInt(c, 16) % 5) })),
})

if (check) { console.log(stale ? `${stale} vector files are stale: run node tools/gen-vectors.mjs` : 'vectors: up to date'); process.exit(stale ? 1 : 0) }
