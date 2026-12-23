/** The server answered for another network than the one it was chosen for. */
export class WrongNetwork extends Error {
  override name = 'WrongNetwork'
}

/** Accepts https, or plain http for a node on this computer. */
export function checkRpcUrl(text: string): string | null {
  try {
    const url = new URL(text.trim())
    const local = url.protocol === 'http:' && ['localhost', '127.0.0.1'].includes(url.hostname)
    return url.protocol === 'https:' || local ? url.href : null
  } catch { return null }
}
