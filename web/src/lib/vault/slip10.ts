// Key derivation for Ed25519 from the wallet's seed (SLIP-0010). Every step of the path is hardened.
import { hmac } from '@noble/hashes/hmac.js'
import { sha512 } from '@noble/hashes/sha2.js'
import { stringToBytes } from 'viem'

export function ed25519Secret(seed: Uint8Array, path: number[]): Uint8Array {
  let node = hmac(sha512, stringToBytes('ed25519 seed'), seed)
  for (const index of path) {
    const data = new Uint8Array(37)
    data.set(node.subarray(0, 32), 1)
    new DataView(data.buffer).setUint32(33, index + 0x8000_0000)
    const next = hmac(sha512, node.subarray(32), data)
    node.fill(0)
    data.fill(0)
    node = next
  }
  return node.slice(0, 32)
}
