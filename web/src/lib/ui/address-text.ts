import { kindOf, otherKind } from '../chain'
import type { Network } from '../chain/networks'
import type { AddressCheck, AddressProblem } from '../chain/types'
import type { Key } from '../i18n'
import { t } from '../settings.svelte'

const KEYS: Record<AddressProblem, Key> = { prefix: 'addrPrefix', short: 'addrShort', long: 'addrLong', character: 'addrCharacter', checksum: 'addrChecksum', zero: 'addrZero', length: 'addrLength' }
/** Says what is wrong with an address, and names the other network when it belongs to one. */
export function addressProblem(check: AddressCheck, network: Network, text: string): string {
  if (!check.problem) return ''
  const starts = kindOf(network).start.split(', ')
  const last = starts.pop()!
  const [values, other] = [{ network: network.name, start: starts.length ? t(starts.length > 1 ? 'oneOf' : 'oneOfTwo', { list: starts.join(', '), last }) : last }, otherKind(network, text)]
  return other ? t(values.start ? 'addrOther' : 'addrOtherAny', { ...values, kind: other.name }) : t(KEYS[check.problem], { ...values, n: check.count ?? 0 })
}
