// An app with the real Jabat library and relay, for the tests of the Android app. It prints its link, and then what came of it.
import { createPairing, RpcError } from '@jabat/core'
import { createNonce, verifySignIn } from '@jabat/core/sign-in'
import { startRelay } from '@jabat/relay'

const relay = await startRelay({ port: 0 })
const url = 'https://toko.example/bayar'
const nonce = createNonce()
const domain = 'toko.example'
const pairing = await createPairing({ metadata: { name: 'Toko Kopi', url }, chains: ['eip155:8453', 'eip155:1'], relayUrl: relay.url, signIn: { domain, uri: url, nonce, issuedAt: new Date().toISOString() } })
console.log(pairing.uri)
const session = await pairing.approval
const said = []
if (!session.signIn) throw new Error('The wallet did not sign in')
const { address } = await verifySignIn({ ...session.signIn, domain, nonce })
if (session.accounts[0]?.endsWith(address)) said.push('signed in')
const text = '0x48616c6f'
const signature = await session.request({ chainId: 'eip155:8453', method: 'personal_sign', params: [text, address] })
if (/^0x[0-9a-f]{130}$/.test(String(signature))) said.push('signed')
await session.request({ chainId: 'eip155:8453', method: 'eth_sendTransaction', params: [{ from: address, to: address }] }).catch((e) => said.push(`declined ${e instanceof RpcError ? e.code : e}`))
await session.disconnect()
console.log(said.join(', '))
await relay.close()
process.exit(0)
