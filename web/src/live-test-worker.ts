// The start of the worker that the website loads. It answers "start" with one message for each check, and one at the end.
import { checks, type Group, run } from './live-test'

export type Message = { type: 'plan'; groups: Partial<Record<Group, number>>; total: number } | { type: 'result'; group: Group; kind: string; name: string; ok: boolean; found: string } | { type: 'done'; passed: number; total: number }
const post = (message: Message) => self.postMessage(message)

self.addEventListener('message', async (event: MessageEvent) => {
  if (event.data !== 'start') return
  const list = checks()
  const groups: Partial<Record<Group, number>> = {}
  for (const c of list) groups[c.group] = (groups[c.group] ?? 0) + 1
  post({ type: 'plan', groups, total: list.length })
  const end = await run(({ group, kind, name, ok, found }) => post({ type: 'result', group, kind, name, ok, found: found.slice(0, 120) }), list)
  post({ type: 'done', ...end })
})
