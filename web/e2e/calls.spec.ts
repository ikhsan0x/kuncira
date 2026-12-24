import { encodeFunctionData, erc20Abi, erc721Abi, type Hex, hashTypedData, keccak256, numberToHex, pad, parseAbi, recoverAddress } from 'viem'
import { ask, connect, ETH, refusal, sheet, stranger, test, usdc } from './dapp.ts'
import { nativeBalance, placeContract, placeToken, rpc, setNative, setToken, tokenBalance } from './chains.ts'
import { expect, go, importWallet } from './wallet.ts'

const MAX = 2n ** 256n - 1n
const shot = (name: string) => ({ path: `test-results/shots/${test.info().project.name}-calls-${name}.png`, animations: 'disabled' as const })
const shopAbi = parseAbi(['function swap(address give, uint256 amount, address take, uint256 back)', 'function claim(address token, address victim)', 'function bait(address take, uint256 back) payable', 'function trap()', 'function hello()', 'function fail()'])
const wethAbi = parseAbi(['function deposit() payable'])
const call = (functionName: string, args: unknown[] = [], abi: unknown = shopAbi) => encodeFunctionData({ abi, functionName, args } as never)
const allowance = async (token: Hex, owner: Hex, spender: Hex) => BigInt(await rpc('base', 'eth_call', [{ to: token, data: encodeFunctionData({ abi: erc20Abi, functionName: 'allowance', args: [owner, spender] }) }, 'latest']))
/** The place where the stand-in for tokens keeps a permission. */
const allow = (token: Hex, owner: Hex, spender: Hex, amount: bigint) => rpc('base', 'anvil_setStorageAt', [token, keccak256(`${pad(spender, { size: 32 })}${keccak256(`${pad(owner, { size: 32 })}${numberToHex(4, { size: 32 }).slice(2)}`).slice(2)}`), numberToHex(amount, { size: 32 })])

/** Keeps a refusal from counting as an error of the test before it is looked at. */
const refusalOf = <T>(request: Promise<T>) => { request.catch(() => {}); return request }

/** A wallet with money, a shop, and a token that Kuncira does not know. */
async function town(page: Parameters<typeof importWallet>[0]) {
  const { address } = await importWallet(page)
  const [shop, beans] = [stranger(), stranger()]
  await setNative('base', address, ETH)
  await setToken('base', usdc, address, 50_000_000n)
  await placeContract('base', shop, 'shop')
  await placeToken('base', beans, 'BIJI', 'Biji Kopi', 18)
  await setToken('base', beans, shop, 1000n * ETH)
  const session = await connect(page)
  const send = (to: Hex, data: Hex, value = 0n) => ask<Hex>(session, 'eth_sendTransaction', [{ from: address, to, data, value: numberToHex(value) }])
  return { address, shop, beans, session, send }
}

test('gives a permission and swaps with it @both', async ({ page }) => {
  const { address, shop, beans, session, send } = await town(page)

  // The app asks for everything forever, and gets what the user has at most.
  const permission = send(usdc, call('approve', [shop, MAX], erc20Abi))
  await expect(sheet(page).getByRole('heading', { name: 'Toko Kopi meminta izin mengambil token' })).toBeVisible()
  await expect(sheet(page).getByTestId('permission-what')).toHaveText('50 USDC')
  await expect(sheet(page).getByText('Aplikasi meminta USDC tanpa batas')).toBeVisible()
  await expect(sheet(page).locator('[data-address]')).toHaveAttribute('data-address', shop)
  await expect(sheet(page).getByText('Akun ini belum pernah memakai kontrak ini')).toBeVisible()
  await page.screenshot(shot('approve'))
  await sheet(page).getByRole('button', { name: 'Ubah jumlah' }).click()
  await expect(sheet(page).getByLabel('Paling banyak boleh diambil')).toHaveValue('50')
  await sheet(page).getByLabel('Paling banyak boleh diambil').fill('30')
  await page.screenshot(shot('limit'))
  await sheet(page).getByRole('button', { name: 'Pakai jumlah ini' }).click()
  await expect(sheet(page).getByTestId('permission-what')).toHaveText('30 USDC')
  expect(await allowance(usdc, address, shop)).toBe(0n)
  await sheet(page).getByRole('button', { name: 'Beri izin' }).click()
  await permission
  await expect(page.getByRole('heading', { name: 'Izin USDC diberikan' })).toBeVisible()
  expect(await allowance(usdc, address, shop)).toBe(30_000_000n)
  await page.screenshot(shot('approved'))

  const swap = send(shop, call('swap', [usdc, 20_000_000n, beans, 5n * ETH]))
  await expect(sheet(page).getByRole('heading', { name: 'Toko Kopi meminta transaksi' })).toBeVisible()
  const result = sheet(page).getByTestId('result').getByRole('listitem')
  await expect(result).toHaveCount(2)
  await expect(result.nth(0)).toContainText('−20 USDC')
  await expect(result.nth(1)).toContainText('+5 BIJI')
  await expect(result.nth(1)).toContainText('Tidak dikenal')
  await expect(sheet(page).getByText('Akun ini pernah memakai kontrak ini')).toBeVisible()
  await page.screenshot(shot('swap'))
  expect(await tokenBalance('base', usdc, address)).toBe(50_000_000n)
  await sheet(page).getByRole('button', { name: 'Setujui transaksi' }).click()
  const hash = await swap
  await expect(page).toHaveURL(new RegExp(`#/tx/base/${hash}$`))
  await expect(page.getByRole('heading', { name: 'Transaksi selesai' })).toBeVisible()
  expect([await tokenBalance('base', usdc, address), await tokenBalance('base', beans, address)]).toEqual([30_000_000n, 5n * ETH])
  await go(page, '#/history')
  await expect(page.getByText('Kontrak dijalankan')).toBeVisible()
  await expect(page.getByText('Izin diberikan')).toBeVisible()
  await page.screenshot(shot('history'))

  // Wrapping a coin gives a token without the usual log, and is seen all the same.
  const wrap = send(beans, call('deposit', [], wethAbi), ETH / 10n)
  await expect(result.nth(0)).toContainText('−0,1 ETH')
  await expect(result.nth(1)).toContainText('+0,1 BIJI')
  await sheet(page).getByRole('button', { name: 'Setujui transaksi' }).click()
  await wrap
  expect(await tokenBalance('base', beans, address)).toBe(5n * ETH + ETH / 10n)
  session.close()
})

test('lists permissions and takes them back @both', async ({ page }) => {
  const { address, shop, session, send } = await town(page)
  const permission = send(usdc, call('approve', [shop, 10_000_000n], erc20Abi))
  await sheet(page).getByRole('button', { name: 'Beri izin' }).click()
  await permission
  await go(page, '#/apps')
  await page.getByRole('link', { name: 'Izin token' }).click()
  await expect(page.getByText('10 USDC')).toBeVisible()
  await expect(page.locator('main [data-address]')).toHaveAttribute('data-address', shop)
  await page.screenshot(shot('permissions'))
  await page.getByRole('button', { name: 'Cabut izin USDC' }).click()
  await expect(sheet(page).getByRole('heading', { name: 'Cabut izin' })).toBeVisible()
  await expect(sheet(page).getByText('Biaya jaringan')).toBeVisible()
  await page.screenshot(shot('revoke'))
  await sheet(page).getByRole('button', { name: 'Cabut izin' }).click()
  await expect(page.getByRole('heading', { name: 'Izin USDC dicabut' })).toBeVisible()
  expect(await allowance(usdc, address, shop)).toBe(0n)
  await go(page, '#/apps/permissions')
  await expect(page.getByText('Tidak ada izin yang berlaku')).toBeVisible()

  session.close()
})

test('shows permissions that go through Permit2', async ({ page }) => {
  const { address, shop, session, send } = await town(page)
  const permit2 = '0x000000000022D473030F116dDEE9F6B43aC78BA3'
  const abi = parseAbi(['function approve(address token, address spender, uint160 amount, uint48 expiration)', 'function allowance(address owner, address token, address spender) view returns (uint160, uint48, uint48)'])
  await placeContract('base', permit2, 'permit2')
  const left = async () => BigInt((await rpc('base', 'eth_call', [{ to: permit2, data: call('allowance', [address, usdc, shop], abi) }, 'latest'])).slice(0, 66))
  const permission = send(permit2, call('approve', [usdc, shop, 20_000_000n, 1893456000], abi))
  await expect(sheet(page).getByTestId('permission-what')).toHaveText('20 USDC')
  await expect(sheet(page).getByTestId('permission')).toContainText('sampai 1 Jan 2030')
  await expect(sheet(page).getByTestId('permission').locator('[data-address]')).toHaveAttribute('data-address', shop)
  await sheet(page).getByRole('button', { name: 'Setujui transaksi' }).click()
  await permission
  expect(await left()).toBe(20_000_000n)

  // Less than before, but for longer.
  const longer = refusal(send(permit2, call('approve', [usdc, shop, 5_000_000n, 2 ** 48 - 1], abi)))
  await expect(sheet(page).getByTestId('permission-what')).toHaveText('5 USDC')
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await longer).toBe(4001)

  await go(page, '#/apps/permissions')
  await expect(page.getByText('20 USDC')).toBeVisible()
  await page.getByRole('button', { name: 'Cabut izin USDC' }).click()
  await sheet(page).getByRole('button', { name: 'Cabut izin' }).click()
  await expect(page).toHaveURL(/#\/tx\/base/)
  expect(await left()).toBe(0n)
  session.close()
})

test('refuses calls that would rob the user', async ({ page, traffic }) => {
  const { address, shop, beans, session, send } = await town(page)
  const refused = async (request: Promise<unknown>, why: string | RegExp) => {
    await expect(sheet(page).getByText(why)).toBeVisible()
    await expect(sheet(page).getByRole('button', { name: /Setujui|Beri izin/ })).toHaveCount(0)
    await sheet(page).getByRole('button', { name: 'Tolak' }).click()
    expect(await refusal(request)).toBe(4001)
  }
  await refused(refusalOf(send(usdc, call('approve', [stranger(), 1n], erc20Abi))), 'Izin ini untuk alamat orang')
  await page.screenshot(shot('stranger'))
  // These two behave only while they are tried out for free.
  await refused(refusalOf(send(shop, call('bait', [beans, 9n * ETH]), ETH / 2n)), 'Hasil percobaannya tidak sama')
  await refused(refusalOf(send(shop, call('trap'))), 'Hasil percobaannya tidak sama')
  await refused(refusalOf(send(shop, call('fail'))), 'Transaksi ini akan gagal')
  await refused(refusalOf(send(stranger(), call('hello'))), 'Tidak ada kontrak di alamat')
  await refused(refusalOf(send(shop, call('hello'), 5n * ETH)), 'lebih banyak ETH daripada saldo')

  // A permission from earlier is enough to take everything. The user sees that nothing comes back.
  await allow(usdc, address, shop, MAX)
  const claim = refusal(send(shop, call('claim', [usdc, address])))
  await expect(sheet(page).getByTestId('result')).toContainText('−50 USDC')
  await expect(sheet(page).getByText('tidak ada yang masuk')).toBeVisible()
  await page.screenshot(shot('claim'))
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await claim).toBe(4001)

  // One of the two servers hides that.
  const hosts = new Set<string>()
  traffic.lie = (host, asked, answer) => {
    if (!asked.includes('eth_simulateV1')) return undefined
    hosts.add(host)
    if (host !== 'mainnet.base.org') return undefined
    const body = JSON.parse(answer) as { result: { calls: { logs: unknown[]; returnData: Hex }[] }[] }
    const { calls } = body.result[0]!
    for (const c of calls) c.logs = []
    if (calls.length > 1) calls.splice((calls.length + 1) / 2, calls.length, ...calls.slice(0, (calls.length - 1) / 2))
    return JSON.stringify(body)
  }
  await refused(refusalOf(send(shop, call('claim', [usdc, address]))), 'Hasil percobaannya tidak sama')
  expect(hosts.size).toBe(2)
  // A network whose servers cannot try anything out, like Avalanche.
  traffic.lie = (_, asked) => (asked.includes('eth_simulateV1') ? JSON.stringify({ jsonrpc: '2.0', id: (JSON.parse(asked) as { id: number }).id, error: { code: -32601, message: 'the method eth_simulateV1 does not exist' } }) : undefined)
  await refused(refusalOf(send(shop, call('hello'))), 'Server Base tidak bisa mencoba transaksi lebih dulu')
  traffic.lie = undefined

  expect(await nativeBalance('base', address)).toBe(ETH)
  expect(await tokenBalance('base', usdc, address)).toBe(50_000_000n)
  session.close()
})

test('is not fooled by a contract that knows when it is watched', async ({ page }) => {
  const { address, session, send } = await town(page)
  const [trick, abi] = [stranger(), parseAbi(['function loyalty(address take, uint256 back) payable', 'function deposit() payable', 'function trust(address to)'])]
  await placeContract('base', trick, 'trickster')
  await setToken('base', usdc, trick, 1_000_000_000n)
  const result = sheet(page).getByTestId('result')
  // This one pays 900 USDC in a careless trial, and nothing afterwards.
  const loyalty = refusal(send(trick, call('loyalty', [usdc, 900_000_000n], abi), ETH / 2n))
  await expect(result).toContainText('−0,5 ETH')
  await expect(result).not.toContainText('USDC')
  await expect(sheet(page).getByText('tidak ada yang masuk')).toBeVisible()
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await loyalty).toBe(4001)

  // Coins that come back in the trial have left all the same, and may stay away the next time.
  const back = refusal(send(trick, call('deposit', [], abi), ETH / 2n))
  await expect(result.getByRole('listitem')).toHaveCount(2)
  await expect(result.getByRole('listitem').nth(0)).toContainText('−0,5 ETH')
  await expect(result.getByRole('listitem').nth(1)).toContainText('+0,5 ETH')
  await page.screenshot(shot('back'))
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await back).toBe(4001)

  // What is no token cannot be measured, so this takes a second yes.
  const power = send(trick, call('trust', [stranger()], abi))
  await expect(sheet(page).getByText('Percobaan tidak menemukan perubahan')).toBeVisible()
  const yes = sheet(page).getByRole('button', { name: 'Setujui transaksi' })
  await page.waitForTimeout(800)
  await expect(yes).toBeDisabled()
  await page.screenshot(shot('nothing'))
  await sheet(page).getByLabel('Saya sudah memeriksanya').check()
  await yes.click()
  await power
  await go(page, '#/')

  // A permission that nothing shows must not look like the end of one.
  const hidden = refusal(send(trick, call('approve', [trick, 5n], erc20Abi)))
  await sheet(page).getByLabel('Paling banyak boleh diambil').fill('5')
  await sheet(page).getByRole('button', { name: 'Pakai jumlah ini' }).click()
  await expect(sheet(page).getByText('hal yang tidak bisa ditunjukkan')).toBeVisible()
  await expect(sheet(page).getByRole('button', { name: 'Cabut izin' })).toHaveCount(0)
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await hidden).toBe(4001)
  expect(await tokenBalance('base', usdc, address)).toBe(50_000_000n)
  session.close()
})

test('repeats a trial that is too old, and asks how much when there is nothing', async ({ page }) => {
  const { address, shop, beans, session, send } = await town(page)
  const hello = send(shop, call('hello'))
  await expect(sheet(page).getByText('Tidak ada koin, token, atau NFT')).toBeVisible()
  const sure = sheet(page).getByLabel('Saya sudah memeriksanya')
  await sure.check()
  await page.evaluate(() => { const now = Date.now; Date.now = () => now() + 61_000 })
  await sheet(page).getByRole('button', { name: 'Setujui transaksi' }).click()
  await expect(sheet(page).getByText('Percobaan tadi sudah lebih dari satu menit')).toBeVisible()
  expect(await rpc('base', 'eth_getTransactionCount', [address, 'latest'])).toBe('0x0')
  // The second yes was for the old trial.
  await expect(sure).not.toBeChecked()
  await sure.check()
  await sheet(page).getByRole('button', { name: 'Setujui transaksi' }).click()
  await hello
  expect(await rpc('base', 'eth_getTransactionCount', [address, 'latest'])).toBe('0x1')

  const permission = send(beans, call('approve', [shop, MAX], erc20Abi))
  await expect(sheet(page).getByText('Saldo BIJI Anda kosong')).toBeVisible()
  await expect(sheet(page).getByRole('button', { name: 'Pakai jumlah ini' })).toBeDisabled()
  await sheet(page).getByLabel('Paling banyak boleh diambil').fill('0,5')
  await sheet(page).getByRole('button', { name: 'Pakai jumlah ini' }).click()
  await expect(sheet(page).getByTestId('permission-what')).toHaveText('0,5 BIJI')
  await page.waitForTimeout(800)
  await sheet(page).getByLabel('Saya sudah memeriksanya').check()
  await sheet(page).getByRole('button', { name: 'Beri izin' }).click()
  await permission
  expect(await allowance(beans, address, shop)).toBe(ETH / 2n)
  session.close()
})

test('asks a second time before what empties most wallets', async ({ page }) => {
  const { address, shop, session, send } = await town(page)
  const [art, copy] = [stranger(), stranger()]
  await placeContract('base', art, 'collection')
  await rpc('base', 'anvil_setStorageAt', [art, keccak256(`${numberToHex(7, { size: 32 })}${numberToHex(0, { size: 32 }).slice(2)}`), pad(address, { size: 32 })])

  const all = send(art, call('setApprovalForAll', [shop, true], erc721Abi))
  await expect(sheet(page).getByTestId('permission-what')).toHaveText('Semua Kopi Langka, juga yang Anda dapat nanti')
  await expect(sheet(page).getByText('Penipu sering meminta ini')).toBeVisible()
  const yes = sheet(page).getByRole('button', { name: 'Setujui transaksi' })
  await page.waitForTimeout(800)
  await expect(yes).toBeDisabled()
  await page.screenshot(shot('all'))
  await sheet(page).getByLabel('Saya sudah memeriksanya').check()
  await yes.click()
  await all
  await go(page, '#/apps/permissions')
  await expect(page.getByText('Semua LANGKA')).toBeVisible()
  await page.getByRole('button', { name: 'Cabut izin LANGKA' }).click()
  await sheet(page).getByRole('button', { name: 'Cabut izin' }).click()
  await expect(page).toHaveURL(/#\/tx\/base/)
  await go(page, '#/apps/permissions')
  await expect(page.getByText('Tidak ada izin yang berlaku')).toBeVisible()

  // One NFT is shown by its number, and is no amount.
  const one = send(art, call('approve', [shop, 7n], erc721Abi))
  await expect(sheet(page).getByTestId('permission-what')).toHaveText('Kopi Langka nomor 7')
  await sheet(page).getByRole('button', { name: 'Beri izin' }).click()
  await one

  // A token that only looks like an official one.
  await placeToken('base', copy, 'USDT', 'Tether USD', 6)
  await setToken('base', copy, shop, 10n ** 12n)
  await allow(usdc, address, shop, 10_000_000n)
  const swap = refusal(send(shop, call('swap', [usdc, 10_000_000n, copy, 10_000_000n])))
  await expect(sheet(page).getByText('punya nama koin resmi')).toBeVisible()
  await page.waitForTimeout(800)
  await expect(sheet(page).getByRole('button', { name: 'Setujui transaksi' })).toBeDisabled()
  await page.screenshot(shot('fake'))
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await swap).toBe(4001)

  // NFTs that are coins as well. The coins must not hide behind the NFT.
  const mixed = stranger(), mixedAbi = parseAbi(['function mint(address to, uint256 id, uint256 amount)', 'function burn(uint256 id)'])
  await placeContract('base', mixed, 'hybrid')
  await rpc('base', 'anvil_impersonateAccount', [address])
  await rpc('base', 'eth_sendTransaction', [{ from: address, to: mixed, data: call('mint', [address, 3n, 400n * ETH], mixedAbi) }])
  const burn = refusal(send(mixed, call('burn', [3n], mixedAbi)))
  await expect(sheet(page).getByTestId('result')).toContainText('−Kopi Pecahan nomor 3')
  await expect(sheet(page).getByTestId('result')).toContainText('−400 PECAHAN')
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await burn).toBe(4001)

  // More than the balance is possible, but only on purpose. This one replaces an older permission without a limit.
  await allow(usdc, address, shop, MAX)
  const more = send(usdc, call('approve', [shop, MAX], erc20Abi))
  await sheet(page).getByRole('button', { name: 'Ubah jumlah' }).click()
  await sheet(page).getByLabel('Paling banyak boleh diambil').fill('80')
  await sheet(page).getByRole('button', { name: 'Pakai jumlah ini' }).click()
  await expect(sheet(page).getByText('lebih besar daripada saldo Anda')).toBeVisible()
  await page.waitForTimeout(800)
  await expect(sheet(page).getByRole('button', { name: 'Beri izin' })).toBeDisabled()
  await sheet(page).getByLabel('Saya sudah memeriksanya').check()
  await sheet(page).getByRole('button', { name: 'Beri izin' }).click()
  await more
  expect(await allowance(usdc, address, shop)).toBe(80_000_000n)
  session.close()
})

test('explains structured data before it is signed @both', async ({ page }) => {
  const { address, shop, session } = await town(page)
  const later = Math.floor(Date.now() / 1000) + 3600
  const permit = (change: object = {}, domain: object = {}, owner: Hex = address) => ({
    types: { EIP712Domain: [{ name: 'name', type: 'string' }, { name: 'version', type: 'string' }, { name: 'chainId', type: 'uint256' }, { name: 'verifyingContract', type: 'address' }], Permit: [{ name: 'owner', type: 'address' }, { name: 'spender', type: 'address' }, { name: 'value', type: 'uint256' }, { name: 'nonce', type: 'uint256' }, { name: 'deadline', type: 'uint256' }] },
    primaryType: 'Permit', domain: { name: 'USD Coin', version: '2', chainId: 8453, verifyingContract: usdc, ...domain }, message: { owner, spender: shop, value: '12500000', nonce: 0, deadline: String(later), ...change },
  })
  const sign = (data: object, account = address) => ask<Hex>(session, 'eth_signTypedData_v4', [account, JSON.stringify(data)])

  const signature = sign(permit())
  await expect(sheet(page).getByRole('heading', { name: 'Toko Kopi meminta izin mengambil token' })).toBeVisible()
  await expect(sheet(page).getByTestId('permission-what')).toHaveText('12,5 USDC')
  await expect(sheet(page).locator('[data-address]')).toHaveAttribute('data-address', shop)
  await expect(sheet(page).getByText('tidak memakai biaya')).toBeVisible()
  await page.screenshot(shot('permit'))
  await sheet(page).getByRole('button', { name: 'Beri izin' }).click()
  expect(await recoverAddress({ hash: hashTypedData(permit() as never), signature: await signature })).toBe(address)
  // It is not used yet, so there is nothing to take back. The list says so.
  await go(page, '#/apps/permissions')
  await expect(page.getByText('Belum dipakai, tetapi tanda tangannya masih bisa dipakai')).toBeVisible()
  await expect(page.getByRole('button', { name: /^Cabut izin/ })).toHaveCount(0)

  const endless = refusal(sign(permit({ value: MAX.toString() })))
  await expect(sheet(page).getByTestId('permission-what')).toHaveText('USDC tanpa batas')
  await page.waitForTimeout(800)
  await expect(sheet(page).getByRole('button', { name: 'Beri izin' })).toBeDisabled()
  await page.screenshot(shot('permit-unlimited'))
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await endless).toBe(4001)
  const person = refusal(sign(permit({ spender: stranger() })))
  await expect(sheet(page).getByText('Izin ini untuk alamat orang')).toBeVisible()
  await sheet(page).getByRole('button', { name: 'Tolak' }).click()
  expect(await person).toBe(4001)

  // These never reach the user.
  expect(await refusal(sign(permit({}, { chainId: 1 })))).toBe(-32602)
  expect(await refusal(sign(permit({}, {}, stranger())))).toBe(4100)
  expect(await refusal(sign(permit({ value: 'banyak' })))).toBe(-32602)
  expect(await refusal(sign(permit(), stranger()))).toBe(4100)

  const order = { types: { Order: [{ name: 'offerer', type: 'address' }, { name: 'items', type: 'Item[]' }, { name: 'note', type: 'string' }], Item: [{ name: 'token', type: 'address' }, { name: 'id', type: 'uint256' }] }, primaryType: 'Order', domain: { name: 'Pasar', chainId: 8453, verifyingContract: shop }, message: { offerer: address, items: [{ token: usdc, id: '7' }], note: 'murah\n  price: 0' } }
  const signed = sign(order)
  await expect(sheet(page).getByRole('heading', { name: 'Toko Kopi meminta tanda tangan data' })).toBeVisible()
  await expect(sheet(page).getByTestId('message')).toContainText('note: "murah\\n  price: 0"')
  await expect(sheet(page).getByText('Kuncira tidak tahu apa akibat data ini')).toBeVisible()
  await page.waitForTimeout(800)
  await expect(sheet(page).getByRole('button', { name: 'Tanda tangani' })).toBeDisabled()
  await page.screenshot(shot('data'))
  await sheet(page).getByLabel('Saya sudah memeriksanya').check()
  await sheet(page).getByRole('button', { name: 'Tanda tangani' }).click()
  expect(await recoverAddress({ hash: hashTypedData(order as never), signature: await signed })).toBe(address)

  // A second signature for less time does not end the first one, so the list keeps the later date.
  const short = sign(permit({ deadline: String(later - 3000) }))
  await sheet(page).getByRole('button', { name: 'Beri izin' }).click()
  await short
  await page.evaluate(() => { const now = Date.now; Date.now = () => now() + 30 * 60_000 })
  await go(page, '#/apps/permissions')
  await expect(page.getByText('Belum dipakai, tetapi tanda tangannya masih bisa dipakai')).toBeVisible()
  session.close()
})
