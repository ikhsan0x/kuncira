import type { Key } from './i18n'
import { t } from './settings.svelte'
import type { PasskeyProblem } from './vault/passkey-keys'

const MESSAGE: Record<PasskeyProblem, Key> = { 'no-secret': 'pkNoSecret', 'device-only': 'pkDeviceOnly', changed: 'pkChanged', broken: 'pkBroken' }
/** Errors from the vault worker have lost their class, but not their name and message. */
export function passkeyMessage(e: unknown): string {
  const { name, message } = e as Error
  return name === 'PasskeyError' && message in MESSAGE ? t(MESSAGE[message as PasskeyProblem]) : t('pkFailed', { reason: message || name })
}
