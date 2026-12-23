import type { AddressCheck, AddressProblem } from '../chain/types'
import type { Key } from '../i18n'
import { t } from '../settings.svelte'

const KEYS: Record<AddressProblem, Key> = { prefix: 'addrPrefix', short: 'addrShort', long: 'addrLong', character: 'addrCharacter', checksum: 'addrChecksum', zero: 'addrZero' }
export const addressProblem = (check: AddressCheck) => (check.problem ? t(KEYS[check.problem], { n: check.count ?? 0 }) : '')
