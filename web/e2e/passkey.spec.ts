// Wallets from passkeys, with the browser's own virtual password manager. Passkeys need a name such as localhost, not an IP address.
import type { CDPSession, Page } from '@playwright/test'
import { choosePassword, expect, go, readAddress, test } from './wallet.ts'

const HOME = 'http://localhost:8420/'
const shot = (name: string) => ({ path: `test-results/shots/${test.info().project.name}-passkey-${name}.png` })
type Manager = { cdp: CDPSession; id: string }

/** Adds a password manager to the browser. By default it syncs passkeys and gives a secret, as Google's and Apple's do. */
async function manager(page: Page, options: Record<string, unknown> = {}): Promise<Manager> {
  const cdp = await page.context().newCDPSession(page)
  await cdp.send('WebAuthn.enable')
  const { authenticatorId } = await cdp.send('WebAuthn.addVirtualAuthenticator', {
    options: { protocol: 'ctap2', ctap2Version: 'ctap2_1', transport: 'internal', hasResidentKey: true, hasUserVerification: true, isUserVerified: true, automaticPresenceSimulation: true, hasPrf: true, defaultBackupEligibility: true, defaultBackupState: true, ...options } as never,
  })
  return { cdp, id: authenticatorId }
}
const passkeys = async (m: Manager) => (await m.cdp.send('WebAuthn.getCredentials', { authenticatorId: m.id })).credentials
const press = (page: Page, name: string) => page.getByRole('button', { name, exact: true }).filter({ visible: true }).click()
async function create(page: Page) {
  await page.goto(HOME)
  await press(page, 'Buat dengan sidik jari')
  await press(page, 'Simpan passkey')
  await press(page, 'Uji sekarang')
}
const opened = (page: Page) => expect(page.getByRole('heading', { name: 'Saldo total' })).toBeVisible()
const erase = async (page: Page) => {
  await go(page, '#/settings')
  await press(page, 'Hapus wallet dari perangkat ini')
  await expect(page.getByText('passkey tetap ada di pengelola password')).toBeVisible()
  await page.getByLabel('Ketik HAPUS untuk melanjutkan').fill('HAPUS')
  await press(page, 'Hapus wallet')
}

test('creates, opens and restores a wallet with a passkey @both', async ({ page, traffic }) => {
  const m = await manager(page)
  await page.goto(HOME)
  await expect(page.getByRole('button', { name: 'Buat dengan sidik jari' })).toBeVisible()
  await page.screenshot(shot('start'))
  await press(page, 'Buat dengan sidik jari')
  await page.screenshot(shot('save'))
  await press(page, 'Simpan passkey')
  await expect(page.getByRole('heading', { name: 'Uji pemulihannya' })).toBeVisible()
  await page.screenshot(shot('test'))
  await press(page, 'Uji sekarang')
  await opened(page)
  await expect(page.getByText('Cadangan Anda baru passkey')).toBeVisible()
  await page.screenshot(shot('home'))
  const address = await readAddress(page)
  const [saved] = await passkeys(m)
  expect(saved).toMatchObject({ rpId: 'localhost', isResidentCredential: true, backupState: true })
  expect(Buffer.from(saved!.userHandle!, 'base64')).toHaveLength(64)

  // Nothing of the wallet is stored in the open, and there is no secret at all.
  const stored = await page.evaluate(async () => {
    const db = await new Promise<IDBDatabase>((r) => { const q = indexedDB.open('kuncira'); q.onsuccess = () => r(q.result) })
    const all = await new Promise<Record<string, unknown>[]>((r) => { const q = db.transaction('vault').objectStore('vault').getAll(); q.onsuccess = () => r(q.result) })
    db.close()
    return { keys: Object.keys(all[0]!).sort(), text: JSON.stringify([all, { ...localStorage }, { ...sessionStorage }]) }
  })
  expect(stored.keys).toEqual(['passkey', 'state', 'version'])
  expect(stored.text).not.toContain(address)

  await press(page, 'Kunci sekarang')
  await expect(page.getByRole('heading', { name: 'Wallet terkunci' })).toBeVisible()
  await page.screenshot(shot('locked'))
  await press(page, 'Buka dengan sidik jari')
  await opened(page)
  expect(await readAddress(page)).toBe(address)
  await page.reload()
  await press(page, 'Buka dengan sidik jari')
  await opened(page)

  // The words can be written down later. The reminder stays until they were checked.
  await go(page, '#/settings')
  await expect(page.getByText('Belum dicatat')).toBeVisible()
  await expect(page.getByText('Ganti password')).toHaveCount(0)
  await page.screenshot(shot('settings'))
  await go(page, '#/settings/seed')
  await press(page, 'Tampilkan')
  await expect(page.locator('ol li b')).toHaveCount(12)
  const phrase = await page.locator('ol li b').allTextContents()
  expect(phrase).toHaveLength(12)
  await press(page, 'Sudah saya catat')
  const position = async () => Number((await page.locator('legend').textContent())!.match(/\d+/)![0])
  for (let i = 0; i < 3; i++) await page.locator('fieldset').getByRole('button', { name: phrase[(await position()) - 1]!, exact: true }).click()
  await press(page, 'Lanjut')
  await expect(page.getByText('Catatan Anda benar')).toBeVisible()
  await go(page, '#/')
  await expect(page.getByText('Cadangan Anda baru passkey')).toHaveCount(0)

  // A new device has the passkey, and nothing else.
  await erase(page)
  await press(page, 'Pulihkan dengan sidik jari')
  await page.screenshot(shot('restore'))
  await press(page, 'Pilih passkey')
  await opened(page)
  expect(await readAddress(page)).toBe(address)

  // The twelve words open the same wallet without the passkey.
  await erase(page)
  await press(page, 'Pakai seed phrase yang ada')
  await page.getByLabel('Seed phrase').fill(phrase.join(' '))
  await press(page, 'Lanjut buat password')
  await choosePassword(page)
  await press(page, 'Pulihkan wallet')
  await opened(page)
  expect(await readAddress(page)).toBe(address)
  await expect(page.getByText('Cadangan Anda baru passkey')).toHaveCount(0)

  // Servers saw addresses, but no word list, no handle and no name of the passkey.
  const sent = traffic.asked.map((a) => a.body).join('\n')
  expect(sent.length).toBeGreaterThan(100)
  for (const secret of [phrase.join(' '), saved!.userHandle!, saved!.credentialId, saved!.privateKey]) expect(sent).not.toContain(secret)
})

test('makes no wallet when the passkey is no backup', async ({ page }) => {
  const m = await manager(page, { defaultBackupEligibility: false, defaultBackupState: false })
  await create(page)
  await expect(page.getByText('hanya ada di perangkat ini, jadi bukan cadangan')).toBeVisible()
  await page.screenshot(shot('device-only'))
  await expect(page.getByRole('button', { name: 'Simpan passkey' })).toBeVisible()
  // The password manager is asked to drop a passkey that no wallet uses.
  await expect.poll(async () => (await passkeys(m)).length).toBe(0)
  await page.reload()
  await expect(page.getByRole('button', { name: 'Buat dengan sidik jari' })).toBeVisible()
})

test('makes no wallet when the password manager gives no secret', async ({ page }) => {
  await manager(page, { hasPrf: false })
  await create(page)
  await expect(page.getByText('tidak bisa menyimpan wallet')).toBeVisible()
  await page.reload()
  await expect(page.getByRole('button', { name: 'Buat dengan sidik jari' })).toBeVisible()
})

test('makes no wallet when the test gives another secret', async ({ page }) => {
  await manager(page)
  await page.addInitScript(() => {
    const get = navigator.credentials.get.bind(navigator.credentials)
    navigator.credentials.get = async (options) => {
      const real = (await get(options)) as PublicKeyCredential
      return new Proxy(real, { get: (o, k) => (k === 'getClientExtensionResults' ? () => ({ prf: { results: { first: new Uint8Array(32).map((_, i) => i).buffer } } }) : k === 'response' ? o.response : (o as never)[k]) })
    }
  })
  await create(page)
  await expect(page.getByText('hasil yang berbeda dari sebelumnya')).toBeVisible()
  await page.reload()
  await expect(page.getByRole('button', { name: 'Buat dengan sidik jari' })).toBeVisible()
})

test('says when the passkey is not in the cloud yet, and notices when it is', async ({ page }) => {
  const m = await manager(page, { defaultBackupState: false })
  await create(page)
  await opened(page)
  await expect(page.getByText('Passkey belum tersimpan di cloud')).toBeVisible()
  await page.screenshot(shot('waiting'))
  const [saved] = await passkeys(m)
  await m.cdp.send('WebAuthn.setCredentialProperties', { authenticatorId: m.id, credentialId: saved!.credentialId, backupState: true })
  await press(page, 'Kunci sekarang')
  await press(page, 'Buka dengan sidik jari')
  await expect(page.getByText('Cadangan Anda baru passkey')).toBeVisible()
})

test('stays closed when the user says no or the passkey is gone', async ({ page }) => {
  const m = await manager(page)
  // The virtual password manager locks itself after a few refusals, so the browser's answer to one is given here.
  await page.addInitScript(() => {
    const real = navigator.credentials
    const [create, get] = [real.create.bind(real), real.get.bind(real)]
    const ask = <T>(work: () => Promise<T>) => ((globalThis as { refuse?: boolean }).refuse ? Promise.reject(new DOMException('The user said no', 'NotAllowedError')) : work())
    real.create = (o) => ask(() => create(o))
    real.get = (o) => ask(() => get(o))
  })
  const verify = (yes: boolean) => page.evaluate((refuse) => { (globalThis as { refuse?: boolean }).refuse = refuse }, !yes)
  await page.goto(HOME)
  await press(page, 'Buat dengan sidik jari')
  await verify(false)
  await press(page, 'Simpan passkey')
  await expect(page.getByText('Dibatalkan, atau tidak ada passkey yang cocok')).toBeVisible()
  expect(await passkeys(m)).toHaveLength(0)
  await verify(true)
  await press(page, 'Simpan passkey')
  await expect(page.getByRole('heading', { name: 'Uji pemulihannya' })).toBeVisible()
  await verify(false)
  await press(page, 'Uji sekarang')
  await expect(page.getByText('Dibatalkan, atau tidak ada passkey yang cocok')).toBeVisible()
  await verify(true)
  await press(page, 'Uji sekarang')
  await opened(page)

  await press(page, 'Kunci sekarang')
  await m.cdp.send('WebAuthn.clearCredentials', { authenticatorId: m.id })
  await press(page, 'Buka dengan sidik jari')
  await expect(page.getByText('Dibatalkan, atau tidak ada passkey yang cocok')).toBeVisible({ timeout: 70_000 })
  await press(page, 'Passkey tidak bisa dipakai')
  await expect(page.getByText('Tanpa passkey dan tanpa 12 kata')).toBeVisible()
  await page.screenshot(shot('lost'))
})
