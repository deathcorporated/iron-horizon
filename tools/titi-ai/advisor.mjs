import { createHash } from 'node:crypto'
import { constants } from 'node:fs'
import { lstat, open, writeFile } from 'node:fs/promises'
import { join } from 'node:path'

const guideUrl = new URL(
  '../../sborka/titi-helper/src/main/resources/data/ironhorizon_titi/titi_guide.json',
  import.meta.url,
)
const ragUrl = new URL(
  '../../sborka/titi-helper/src/main/resources/data/ironhorizon_titi/titi_rag.json',
  import.meta.url,
)
const version = 'ironhorizon-titi-advice-v1'
export const cacheName = 'ironhorizon-titi-ai-hints.tsv'
const topicId = /^[a-z][a-z0-9_]{0,47}$/
const stageId = /^[a-z0-9][a-z0-9_-]{0,47}$/
const liveTopicId = /^[a-z][a-z0-9_-]{0,51}$/
const modelSlug = /^[a-z0-9][a-z0-9._:-]{0,95}$/
export const DEFAULT_LIVE_MODEL = 'gpt-6-luna'
const maxReplyBytes = 128
const exactId = (pattern, value) =>
  typeof value === 'string' && value === value.trim() && pattern.test(value)

export const hintId = text =>
  'h_' + createHash('sha256').update(text, 'utf8').digest('hex').slice(0, 16)

const shortText = (value, limit) =>
  typeof value === 'string' && value.trim().length > 0 && value.isWellFormed() &&
  Buffer.byteLength(value, 'utf8') <= limit && !/[\u0000-\u001f\u007f]/u.test(value)

export function parseGuide(data) {
  return parseTopics(data, topicId, 160, 1024, 6)
}

function parseTopics(data, pattern, titleBytes, hintBytes, maxHints) {
  if (!Array.isArray(data) || data.length === 0 || data.length > 64) {
    throw new Error('Неверный формат локальной книги подсказок.')
  }
  const seen = new Set()
  return Object.freeze(data.map(entry => {
    if (!entry || !exactId(pattern, entry.id) ||
        seen.has(entry.id) || !shortText(entry.title, titleBytes) ||
        !Array.isArray(entry.hints) || entry.hints.length === 0 ||
        entry.hints.length > maxHints || !entry.hints.every(text => shortText(text, hintBytes))) {
      throw new Error('Неверная запись в локальной книге подсказок.')
    }
    seen.add(entry.id)
    const choices = entry.hints.map(text => Object.freeze({ id: hintId(text), text }))
    if (new Set(choices.map(choice => choice.id)).size !== choices.length) {
      throw new Error('Повторяющиеся подсказки в локальной книге.')
    }
    return Object.freeze({ id: entry.id, title: entry.title, choices: Object.freeze(choices) })
  }))
}

/** Projects the packaged RAG to a topic title and immutable hints only. */
export function parseRag(data) {
  if (data?.schema !== 1 || !Array.isArray(data.stages) || data.stages.length > 32) {
    throw new Error('Неверная версия локального индекса подсказок.')
  }
  const stages = data.stages.map(stage => {
    if (!stage || !exactId(stageId, stage.id)) throw new Error('Неверный ID этапа.')
    return { id: 'rag_' + stage.id, title: stage.title, hints: stage.hints }
  })
  return parseTopics(stages, liveTopicId, 240, 576, 3)
}

async function readJson(url) {
  // Both inputs are fixed assets from the corresponding local code checkout.
  const file = await open(url, constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0) | (constants.O_NONBLOCK ?? 0))
  try {
    const stat = await file.stat()
    if (!stat.isFile() || stat.size > 64 * 1024) throw new Error('Неверный файл локальной книги.')
    const raw = Buffer.alloc(64 * 1024 + 1)
    let length = 0
    while (length < raw.length) {
      const { bytesRead } = await file.read(raw, length, raw.length - length)
      if (!bytesRead) break
      length += bytesRead
    }
    if (length === raw.length) throw new Error('Локальная книга слишком большая.')
    return JSON.parse(new TextDecoder('utf-8', { fatal: true }).decode(raw.subarray(0, length)))
  } finally {
    await file.close()
  }
}

export async function loadGuide({ includeRag = false } = {}) {
  const book = parseGuide(await readJson(guideUrl))
  if (!includeRag) return book
  const rag = parseRag(await readJson(ragUrl))
  const all = [...book, ...rag]
  if (new Set(all.map(topic => topic.id)).size !== all.length) throw new Error('Повторяющийся ID подсказки.')
  return Object.freeze(all)
}

export function findTopic(guide, id) {
  return guide.find(topic => topic.id === id)
}

export function catalogSlugs(models) {
  if (!Array.isArray(models)) return []
  return [...new Set(models.flatMap(model => exactId(modelSlug, model?.slug) ? [model.slug] : []))]
}

/** Use this exact documented model/explicit choice only if exposed for the consenting account. */
export function selectCatalogModel(models, requested = DEFAULT_LIVE_MODEL) {
  return catalogSlugs(models).includes(requested) ? requested : null
}

/** Start at most one optional request; expose no player/game-server state. */
export function chooseHint(topic, { provider, timeoutMs = 4500, signal } = {}) {
  const fallback = Object.freeze({ ...topic.choices[0], source: 'book' })
  if (typeof provider !== 'function' || topic.choices.length < 2 || signal?.aborted) {
    return { outcome: Promise.resolve(fallback), drained: Promise.resolve() }
  }
  const abort = new AbortController()
  const cancel = () => abort.abort()
  signal?.addEventListener('abort', cancel, { once: true })
  const stopped = new Promise(resolve => {
    abort.signal.addEventListener('abort', () => resolve(fallback), { once: true })
  })
  const ms = Number.isSafeInteger(timeoutMs) ? Math.min(5000, Math.max(1, timeoutMs)) : 4500
  const clock = setTimeout(() => abort.abort(), ms)
  let bytes = 0
  const onDelta = delta => {
    bytes += typeof delta === 'string' ? Buffer.byteLength(delta, 'utf8') : maxReplyBytes + 1
    if (bytes > maxReplyBytes) abort.abort()
    abort.signal.throwIfAborted()
  }
  const pending = Promise.resolve().then(async () => {
    try {
      abort.signal.throwIfAborted()
      const text = await provider(topic, { signal: abort.signal, onDelta })
      if (abort.signal.aborted || typeof text !== 'string' ||
          Buffer.byteLength(text, 'utf8') > maxReplyBytes) return fallback
      const match = topic.choices.find(choice => choice.id === text.trim())
      return match ? Object.freeze({ ...match, source: 'chatgpt' }) : fallback
    } catch {
      // Errors may contain private diagnostics. Do not echo them to the player or terminal.
      return fallback
    }
  })
  return {
    outcome: Promise.race([stopped, pending]).finally(() => {
      clearTimeout(clock)
      signal?.removeEventListener('abort', cancel)
    }),
    // Let the official SDK finish persisting any in-flight refresh before quitting.
    drained: pending.then(() => undefined),
  }
}

export function chatGptProvider(client, model) {
  if (!exactId(modelSlug, model)) throw new Error('Неверная модель.')
  return async (topic, { signal, onDelta }) => {
    const session = await client.getSession()
    signal.throwIfAborted()
    if (session.status !== 'connected' || session.sharing !== true) return null
    const response = await client.streamResponse({
      model,
      instructions:
        'Select one existing first hint for a newcomer to this Iron Horizon topic. ' +
        'Reply with its exact ID only. No new instructions, comments, or commands.',
      input: [{ role: 'user', content: JSON.stringify(topic) }],
      signal,
      onDelta,
    })
    return response.text
  }
}

export async function savePreference(configDir, topic, choice) {
  if (choice.source !== 'chatgpt' || !exactId(topicId, topic.id) ||
      !topic.choices.some(candidate => candidate.id === choice.id && candidate.text === choice.text)) {
    throw new Error('Можно сохранить только допустимый выбор из книги.')
  }
  if (!(await lstat(configDir)).isDirectory()) throw new Error('Укажите обычную папку config.')
  const destination = join(configDir, cacheName)
  await writeFile(destination, `${version}\n${topic.id}\t${choice.id}\n`, {
    flag: 'wx',
    mode: 0o600,
  })
  return destination
}
