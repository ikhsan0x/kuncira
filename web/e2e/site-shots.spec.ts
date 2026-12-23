// Pictures of the real app for the website, in both languages and both themes. Runs only when KUNCIRA_SHOTS names a folder.
// tools/export-site.mjs calls it. The money is made up: it lives on the local test chains. Nobody has the key of the addresses any more,
// so there is no picture of a code to scan: somebody could send coins to it.
import { mkdirSync, writeFileSync } from 'node:fs'
import type { Page } from '@playwright/test'
import { type Hex, serializeTransaction } from 'viem'
import { generatePrivateKey, privateKeyToAddress } from 'viem/accounts'
import data from '../../shared/networks.json' with { type: 'json' }
import { DICTIONARY, type Language } from '../src/lib/i18n.ts'
import { newMnemonic } from '../src/lib/vault/entropy.ts'
import { rpc, setNative, setToken } from './chains.ts'
import { expect, go, importWallet, readAddress, reopen, test } from './wallet.ts'

const folder = process.env.KUNCIRA_SHOTS
const ETH = 10n ** 18n
const usdc = data.networks.find((n) => n.id === 'base')!.tokens[0]!.address

/** Browsers can write WebP, so no other program is needed. */
async function save(page: Page, name: string) {
  const png = (await page.screenshot({ animations: 'disabled' })).toString('base64')
  const helper = await page.context().browser()!.newPage()
  const webp = await helper.evaluate(async (source) => {
    const image = new Image()
    image.src = `data:image/png;base64,${source}`
    await image.decode()
    const canvas = Object.assign(document.createElement('canvas'), { width: image.width, height: image.height })
    canvas.getContext('2d')!.drawImage(image, 0, 0)
    return canvas.toDataURL('image/webp', 0.9).split(',')[1]!
  }, png)
  await helper.close()
  writeFileSync(`${folder}/${name}.webp`, Buffer.from(webp, 'base64'))
}
const themes = async (page: Page, name: string) => { for (const theme of ['light', 'dark']) { await page.evaluate((t) => { document.documentElement.dataset.theme = t }, theme); await save(page, `${name}-${theme}`) } }

// The same wallet, the same recipient and the same chain for both languages, so that both show the same transaction.
const [phrase, friend] = [newMnemonic(12), privateKeyToAddress(generatePrivateKey())]
const reviews: Record<string, { unsigned: Hex; marks: Record<string, number[]> }> = {}

test.describe('pictures for the website', () => {
  test.skip(!folder, 'KUNCIRA_SHOTS is not set')
  test.describe.configure({ mode: 'serial' })
  for (const [kind, viewport, deviceScaleFactor] of [['phone', { width: 390, height: 800 }, 2], ['desktop', { width: 1120, height: 700 }, 1.5]] as const) for (const language of ['id', 'en'] as Language[]) test.describe(() => {
    test.use({ viewport, deviceScaleFactor, isMobile: kind === 'phone', hasTouch: kind === 'phone' })
    test(`${kind} ${language}`, async ({ page, traffic }) => {
      mkdirSync(folder!, { recursive: true })
      const t = DICTIONARY[language]
      const start = await rpc('ethereum', 'evm_snapshot')
      const { address } = await importWallet(page, phrase)
      const at = async (network: string) => await readAddress(page, network) as string
      await setNative('ethereum', address, (642n * ETH) / 1000n)
      await setToken('base', usdc, address, 412_500_000n)
      await traffic.bitcoin.fund(await at('bitcoin'), 1_250_000n)
      traffic.solana.fund(await at('solana'), 3_500_000_000n)
      traffic.tron.tokens.set(await at('tron'), 250_000_000n)
      await reopen(page)
      if (language === 'en') {
        await go(page, '#/settings')
        await page.getByLabel(DICTIONARY.id.language).selectOption('en')
        await go(page, '#/accounts')
        await page.getByRole('button', { name: t.rename.replace('{name}', 'Utama') }).click()
        await page.getByLabel(t.accountName).fill('Main')
        await page.getByRole('button', { name: t.save }).click()
        await go(page, '#/')
      }
      await expect(page.getByText(language === 'id' ? '0,0125 BTC' : '0.0125 BTC', { exact: true })).toBeVisible()
      await page.mouse.move(0, 0)
      await themes(page, `${kind}-home-${language}`)
      if (kind === 'desktop') return

      await go(page, '#/send?ethereum/native')
      await page.getByLabel(t.recipient).fill(friend)
      await page.getByLabel(t.amount).fill(language === 'id' ? '0,05' : '0.05')
      await page.getByRole('button', { name: t.next }).click()
      const review = page.getByTestId('review-amount')
      await expect(review).toHaveText(language === 'id' ? '0,05 ETH' : '0.05 ETH')
      await page.evaluate(() => scrollTo(0, 0))
      const box = async (of: ReturnType<Page['locator']>) => { const b = (await of.boundingBox())!; return [b.x / viewport.width, b.y / viewport.height, b.width / viewport.width, b.height / viewport.height].map((n) => Number(n.toFixed(4))) }
      const marks = { amount: await box(review), to: await box(page.locator('[data-address]').last()), fee: await box(page.getByText(t.maxFee).last()) }
      await themes(page, `${kind}-review-${language}`)
      await page.getByRole('button', { name: new RegExp(`^${language === 'id' ? 'Kirim 0,05' : 'Send 0.05'}`) }).click()
      await expect(page.getByRole('heading', { name: language === 'id' ? '0,05 ETH terkirim' : '0.05 ETH sent' })).toBeVisible()
      // What was signed, read back from the chain without the signature.
      const [hash] = (await rpc<{ transactions: Hex[] }>('ethereum', 'eth_getBlockByNumber', ['latest', false])).transactions
      const tx = await rpc<Record<string, Hex>>('ethereum', 'eth_getTransactionByHash', [hash])
      const unsigned = serializeTransaction({ type: 'eip1559', chainId: Number(tx.chainId), nonce: Number(tx.nonce), to: tx.to as Hex, value: BigInt(tx.value!), gas: BigInt(tx.gas!), maxFeePerGas: BigInt(tx.maxFeePerGas!), maxPriorityFeePerGas: BigInt(tx.maxPriorityFeePerGas!) })
      reviews[language] = { unsigned, marks }
      expect(tx.to!.toLowerCase()).toBe(friend.toLowerCase())
      await rpc('ethereum', 'evm_revert', [start])
      writeFileSync(`${folder}/reviews.json`, `${JSON.stringify(reviews, null, 1)}\n`)
    })
  })
})
