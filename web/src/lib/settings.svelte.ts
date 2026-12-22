// Preferences needed before the wallet is unlocked. Nothing here is secret.
import { type Key, type Language, translate } from './i18n'

export type Theme = 'auto' | 'light' | 'dark'
const read = (key: string) => { try { return localStorage.getItem(`kuncira.${key}`) } catch { return null } }
const write = (key: string, value: string) => { try { localStorage.setItem(`kuncira.${key}`, value) } catch { /* private mode */ } }

class Settings {
  language = $state<Language>(read('language') === 'en' || (!read('language') && !/^(id|ms|jv|su)/i.test(navigator.language)) ? 'en' : 'id')
  theme = $state<Theme>((['light', 'dark'] as const).find((t) => t === read('theme')) ?? 'auto')
  idleMinutes = $state([1, 5, 15].find((n) => String(n) === read('idle')) ?? 5)
  separators = $derived(this.language === 'id' ? { group: '.', decimal: ',' } : { group: ',', decimal: '.' })

  setLanguage(v: Language) { this.language = v; write('language', v); this.apply() }
  setTheme(v: Theme) { this.theme = v; write('theme', v); this.apply() }
  setIdle(v: number) { this.idleMinutes = v; write('idle', String(v)) }
  apply() {
    const dark = this.theme === 'dark' || (this.theme === 'auto' && matchMedia('(prefers-color-scheme: dark)').matches)
    document.documentElement.dataset.theme = dark ? 'dark' : 'light'
    document.documentElement.lang = this.language
  }
}
export const settings = new Settings()
export const t = (key: Key, values?: Record<string, string | number>) => translate(settings.language, key, values)
export const dollars = (text: string) => (settings.language === 'id' ? `US$ ${text}` : `$${text}`)
export const showDate = (time: number) => new Intl.DateTimeFormat(settings.language, { day: 'numeric', month: 'short' }).format(time)
export const showDateTime = (time: number) => new Intl.DateTimeFormat(settings.language, { day: 'numeric', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit' }).format(time)
export const showTime = (time: number) => new Intl.DateTimeFormat(settings.language, { hour: '2-digit', minute: '2-digit' }).format(time)
export const list = (items: string[]) => new Intl.ListFormat(settings.language, { type: 'conjunction' }).format(items)
