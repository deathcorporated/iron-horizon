import { createHmac, randomBytes, timingSafeEqual } from 'node:crypto'
import { constants } from 'node:fs'
import { lstat, open, writeFile } from 'node:fs/promises'
import { createServer } from 'node:http'
import { resolve } from 'node:path'
import { chooseHint, findTopic } from './advisor.mjs'

const pairingFile = '.env.chepukha-live'
const pairingVersion = 'chepukha-loopback-v1'
const requestVersion = 'chepukha-request-v1'
const responseVersion = 'chepukha-response-v1'
const mediaType = 'text/plain'
const keyPattern = /^[0-9a-f]{64}$/
const noncePattern = /^[0-9a-f]{32}$/
const topicPattern = /^[a-z][a-z0-9_-]{0,51}$/
const timestampPattern = /^[1-9][0-9]{0,10}$/
const uuidPattern = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/
const nilUuid = '00000000-0000-0000-0000-000000000000'
const maxRequest = 184
const leaseSeconds = 8
const requestIntervalMs = 12_000
const hourlyBudget = 24
const hourMs = 60 * 60 * 1000

const exact = (check, value) => typeof value === 'string' && value === value.trim() && check.test(value)
const signature = (key, message) => createHmac('sha256', key).update(message, 'ascii').digest()
const matches = (key, message, tag) => timingSafeEqual(signature(key, message), Buffer.from(tag, 'hex'))
const prefix = (version, ...args) => [version, ...args, ''].join('\n')
const validPort = value => exact(/^[1-9][0-9]{3,4}$/, value) && Number(value) >= 1024 && Number(value) <= 65535
const validPlayer = value => exact(uuidPattern, value) && value !== nilUuid

async function pairingPath(configDir) {
  if (typeof configDir !== 'string' || !configDir || !(await lstat(configDir)).isDirectory()) {
    throw new Error('Укажите обычную папку config игрового сервера.')
  }
  return resolve(configDir, pairingFile)
}

/** Local transport pairing, never a ChatGPT credential; existing files are not overwritten. */
export async function createPairing(configDir, ownerUuid, port = '43817') {
  if (!validPlayer(ownerUuid) || !validPort(port)) throw new Error('Укажите UUID игрока и порт 1024–65535.')
  const file = await pairingPath(configDir)
  await writeFile(file, prefix(pairingVersion, port, ownerUuid, randomBytes(32).toString('hex')), {
    flag: 'wx', mode: 0o600,
  })
  return file
}

export async function readPairing(configDir) {
  const file = await pairingPath(configDir)
  if (!(await lstat(file)).isFile()) throw new Error('Ожидается обычный файл сопряжения.')
  const handle = await open(file, constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0) | (constants.O_NONBLOCK ?? 0))
  try {
    const info = await handle.stat()
    if (!info.isFile() || (process.platform !== 'win32' && (info.mode & 0o177) !== 0)) {
      throw new Error('Файл сопряжения должен быть закрыт для других пользователей.')
    }
    const data = Buffer.alloc(161)
    const { bytesRead } = await handle.read(data)
    const [version, port, ownerUuid, key, end, extra] = data.subarray(0, bytesRead).toString('latin1').split('\n')
    if (version !== pairingVersion || !validPort(port) || !validPlayer(ownerUuid) || !exact(keyPattern, key) ||
        end !== '' || extra !== undefined) throw new Error('Неверный файл сопряжения.')
    return { port: Number(port), key: Buffer.from(key, 'hex') }
  } finally {
    await handle.close()
  }
}

function send(res, status, text = '') {
  if (res.destroyed || res.writableEnded) return
  res.writeHead(status, {
    'content-type': mediaType,
    'content-length': Buffer.byteLength(text, 'ascii'),
    'cache-control': 'no-store',
    connection: 'close',
  }).end(text)
}

function parseRequest(data, key, now) {
  const [version, time, nonce, topic, tag, end, extra] = data.toString('latin1').split('\n')
  if (version !== requestVersion || end !== '' || extra !== undefined ||
      !exact(timestampPattern, time) || !exact(noncePattern, nonce) ||
      !exact(topicPattern, topic) || !exact(keyPattern, tag) ||
      Math.abs(Number(time) - now) > leaseSeconds ||
      !matches(key, prefix(requestVersion, time, nonce, topic), tag)) return null
  return { nonce, topic }
}

/** Stays on this host. Authenticated requests and replies carry only short allowlisted IDs. */
export async function startHintBridge({ pairing, guide, provider, timeoutMs = 3900 }) {
  const { port, key } = pairing
  if (!Buffer.isBuffer(key) || key.length !== 32) throw new Error('Неверный ключ сопряжения.')
  const attempts = []
  const leases = new Map()
  let busy = false
  let draining = Promise.resolve()
  const server = createServer({
    maxHeaderSize: 2048,
    headersTimeout: 2000,
    requestTimeout: 2000,
    keepAliveTimeout: 700,
    connectionsCheckingInterval: 1000,
  }, (req, res) => {
    async function handle() {
      const length = req.headers['content-length']
      if (req.method !== 'POST' || req.url !== '/v1/hint' || req.socket.remoteAddress !== '127.0.0.1' ||
          req.headers.host !== `127.0.0.1:${req.socket.localPort}` || req.headers.origin !== undefined ||
          req.headers['transfer-encoding'] !== undefined || req.headers['content-type'] !== mediaType ||
          typeof length !== 'string' || !/^[1-9][0-9]{0,2}$/.test(length) || Number(length) > maxRequest) {
        send(res, 400)
        return
      }
      const chunks = []
      let total = 0
      for await (const chunk of req) {
        total += chunk.length
        if (total > maxRequest) { send(res, 400); return }
        chunks.push(chunk)
      }
      const now = Math.floor(Date.now() / 1000)
      const request = parseRequest(Buffer.concat(chunks, total), key, now)
      if (!request) { send(res, 403); return }
      const topic = findTopic(guide, request.topic)
      if (!topic || topic.choices.length < 2) { send(res, 204); return }
      const tick = performance.now()
      while (attempts.length && attempts[0] <= tick - hourMs) attempts.shift()
      for (const [nonce, time] of leases) {
        if (time <= tick - leaseSeconds * 4000) leases.delete(nonce)
      }
      if (busy || leases.has(request.nonce) || attempts.length >= hourlyBudget ||
          (attempts.length && attempts.at(-1) > tick - requestIntervalMs)) {
        send(res, 429)
        return
      }
      if (res.destroyed || req.socket.destroyed) return
      leases.set(request.nonce, tick)
      attempts.push(tick)
      busy = true
      const requestStop = new AbortController()
      res.once('close', () => { if (!res.writableEnded) requestStop.abort() })
      const run = chooseHint(topic, { provider, timeoutMs, signal: requestStop.signal })
      draining = run.drained.finally(() => { busy = false })
      const choice = await run.outcome
      if (choice.source !== 'chatgpt') { send(res, 204); return }
      const tag = signature(key, prefix(responseVersion, request.nonce, topic.id, choice.id)).toString('hex')
      send(res, 200, prefix(choice.id, tag))
    }
    void handle().catch(() => send(res, 204))
  })
  server.maxConnections = 8
  server.maxRequestsPerSocket = 1
  server.setTimeout(5200, socket => socket.destroy())
  server.on('checkContinue', (req, res) => send(res, 417))
  await new Promise((ok, fail) => {
    server.once('error', fail)
    server.listen({ host: '127.0.0.1', port, backlog: 8, exclusive: true }, () => {
      server.removeListener('error', fail)
      ok()
    })
  })
  return {
    server,
    async close() {
      const closed = new Promise(resolve => server.close(resolve))
      server.closeAllConnections()
      await closed
      // Stopping ends the local serving session; allow an already-started SDK
      // refresh to finish its protected write without hanging shutdown.
      let timeout
      try {
        await Promise.race([draining, new Promise(resolve => { timeout = setTimeout(resolve, 6000) })])
      } finally {
        clearTimeout(timeout)
      }
    },
  }
}
