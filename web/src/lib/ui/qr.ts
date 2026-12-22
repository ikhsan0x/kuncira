import encodeQR from 'qr'

/** The dark squares of a QR code without its margin, which the white card around it provides. */
export function qrRows(text: string): boolean[][] {
  return encodeQR(text, 'raw', { ecc: 'medium', border: 1 }).slice(1, -1).map((row) => row.slice(1, -1))
}
