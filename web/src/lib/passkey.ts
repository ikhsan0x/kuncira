// The page's side of a wallet from a passkey: questions to the browser, and checks of its answers. A Web Worker cannot ask them.
// See docs/threat-model.md, "A wallet from a passkey".
import { secureRandom } from './vault/entropy'
import { type Backup, HANDLE_SIZE, PasskeyError, PRF_INPUT, readBackup } from './vault/passkey-keys'

/** A passkey that was just made. Password managers may leave out its secret until it is read again. */
export type NewPasskey = { id: string; handle: Uint8Array<ArrayBuffer>; secret: Uint8Array<ArrayBuffer> | null }
/** What a passkey gave, after all checks. */
export type OpenPasskey = { id: string; handle: Uint8Array<ArrayBuffer>; secret: Uint8Array<ArrayBuffer>; backup: Exclude<Backup, 'device'> }

/** Passkeys belong to this address for good. A copy of the app on another address has its own. */
const site = () => location.hostname
const extensions = () => ({ prf: { eval: { first: new TextEncoder().encode(PRF_INPUT) } } })
const copy = (data: BufferSource) => (data instanceof ArrayBuffer ? new Uint8Array(data.slice(0)) : new Uint8Array(data.buffer as ArrayBuffer, data.byteOffset, data.byteLength).slice())

function secretOf(credential: PublicKeyCredential): Uint8Array<ArrayBuffer> | null {
  const first = credential.getClientExtensionResults().prf?.results?.first
  return first ? copy(first) : null
}

/** Browsers cannot say beforehand whether the password manager gives a secret. This leaves out those that never can. */
export async function passkeysWork(): Promise<boolean> {
  if (typeof PublicKeyCredential === 'undefined' || /^[\d.]+$|:/.test(site())) return false // no passkeys for bare IP addresses
  try {
    const able = await PublicKeyCredential.getClientCapabilities?.()
    if (able?.['extension:prf'] === false) return false
    return await PublicKeyCredential.isUserVerifyingPlatformAuthenticatorAvailable()
  } catch { return false }
}

/** The browser gives this name to "the user said no", and to a question that waited too long. */
const refused = (e: unknown) => e instanceof DOMException && (e.name === 'NotAllowedError' || e.name === 'AbortError')

/** Null means that the user said no. */
export async function makePasskey(name: string): Promise<NewPasskey | null> {
  const handle = secureRandom(HANDLE_SIZE)
  let credential: PublicKeyCredential
  try {
    credential = (await navigator.credentials.create({
      publicKey: {
        rp: { id: site(), name: 'Kuncira' },
        user: { id: handle, name, displayName: name },
        challenge: secureRandom(32),
        pubKeyCredParams: [-7, -257].map((alg) => ({ type: 'public-key', alg })),
        authenticatorSelection: { authenticatorAttachment: 'platform', residentKey: 'required', requireResidentKey: true, userVerification: 'required' },
        attestation: 'none',
        extensions: extensions(),
      },
    })) as PublicKeyCredential
  } catch (e) { if (refused(e)) return null; throw e }
  return { id: credential.id, handle, secret: secretOf(credential) }
}

/**
 * Null means that the user said no. With `made`, this proves that a new passkey gives the same wallet again.
 * With only an id, it opens that passkey. With neither, the user chooses one.
 */
export async function readPasskey(wanted: { id?: string; made?: NewPasskey } = {}): Promise<OpenPasskey | null> {
  const { made, id = made?.id } = wanted
  let credential: PublicKeyCredential
  try {
    credential = (await navigator.credentials.get({
      publicKey: {
        rpId: site(), challenge: secureRandom(32), userVerification: 'required', extensions: extensions(),
        allowCredentials: id ? [{ type: 'public-key', id: Uint8Array.fromBase64(id, { alphabet: 'base64url' }) }] : [],
      },
    })) as PublicKeyCredential
  } catch (e) { if (refused(e)) return null; throw e }
  const response = credential.response as AuthenticatorAssertionResponse
  const backup = readBackup(new Uint8Array(response.authenticatorData), site())
  const secret = secretOf(credential)
  if (!secret || secret.length !== 32) throw new PasskeyError('no-secret')
  // Some password managers leave the handle out when they are asked for one passkey. The vault knows it then.
  const named = response.userHandle?.byteLength ? copy(response.userHandle) : null
  if (made && ((named && !same(named, made.handle)) || (made.secret && !same(secret, made.secret)))) throw new PasskeyError('changed')
  if (backup === 'device') throw new PasskeyError('device-only')
  const handle = named ?? made?.handle ?? null
  if (!handle && !id) throw new PasskeyError('broken')
  return { id: credential.id, handle: handle ?? new Uint8Array(0), secret, backup }
}
const same = (a: Uint8Array, b: Uint8Array) => a.length === b.length && a.every((v, i) => v === b[i])

/** Asks the password manager to remove a passkey that no wallet uses. Not every browser can do that. */
export async function forgetPasskey(id: string) {
  try { await (PublicKeyCredential as { signalUnknownCredential?(o: { rpId: string; credentialId: string }): Promise<void> }).signalUnknownCredential?.({ rpId: site(), credentialId: id }) } catch { /* it stays, which does no harm */ }
}
