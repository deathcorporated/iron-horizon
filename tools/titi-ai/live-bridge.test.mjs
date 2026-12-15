import assert from 'node:assert/strict'
import { execFile } from 'node:child_process'
import { createHmac, randomBytes } from 'node:crypto'
import { chmod, mkdtemp, rm, symlink, writeFile } from 'node:fs/promises'
import { createServer, request } from 'node:http'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { promisify } from 'node:util'
import { test } from 'node:test'
import { catalogSlugs, chatGptProvider, DEFAULT_LIVE_MODEL, loadGuide, findTopic, parseRag,
  selectCatalogModel } from './advisor.mjs'
import { createPairing, readPairing, startHintBridge } from './live-bridge.mjs'

const exec = promisify(execFile)
const owner = '17d85540-abf0-4bdb-b002-3a35756280c8'
const guide = await loadGuide({ includeRag: true })
const topic = findTopic(guide, 'servo_drive')
const sign = (message, key) => createHmac('sha256', key).update(message).digest('hex')

async function config(t) {
  const dir = await mkdtemp(join(tmpdir(), 'chepukha-bridge-'))
  t.after(() => rm(dir, { recursive: true, force: true }))
  return dir
}

function send(port, data, headers = {}) {
  return new Promise((ok, fail) => {
    const requestHeaders = { 'content-type': 'text/plain', 'content-length': Buffer.byteLength(data), ...headers }
    const req = request({ host: '127.0.0.1', port, path: '/v1/hint', method: 'POST', headers: requestHeaders }, res => {
      let output = ''
      res.setEncoding('utf8').on('data', value => { output += value }).on('end', () => ok([res.statusCode, output]))
    })
    req.once('error', fail)
    req.end(data)
  })
}

function signed(key, id, { nonce = randomBytes(16).toString('hex'), lag = 0 } = {}) {
  const input = `chepukha-request-v1\n${Math.floor(Date.now() / 1000) - lag}\n${nonce}\n${id}\n`
  return { nonce, body: input + sign(input, key) + '\n' }
}

async function bridge(t, provider, timeoutMs) {
  const key = randomBytes(32)
  const started = await startHintBridge({ pairing: { key, port: 0 }, guide, provider, timeoutMs })
  t.after(() => started.close())
  const { port, address } = started.server.address()
  assert.equal(address, '127.0.0.1')
  return { key, port }
}

test('pairing is exclusive, local-only and checks owner/file format', async t => {
  const dir = await config(t)
  await assert.rejects(createPairing(dir, 'not-an-account'))
  await assert.rejects(createPairing(dir, owner, '43817\n'))
  const keyfile = await createPairing(dir, owner, '43999')
  const pairing = await readPairing(dir)
  assert.equal(pairing.port, 43999)
  assert.equal(pairing.key.length, 32)
  assert.deepEqual(Object.keys(pairing).sort(), ['key', 'port'])
  await assert.rejects(createPairing(dir, owner))
  if (process.platform !== 'win32') {
    await chmod(keyfile, 0o644)
    await assert.rejects(readPairing(dir))
    const other = await config(t)
    await symlink(keyfile, join(other, '.env.chepukha-live'))
    await assert.rejects(readPairing(other))
  }
})

test('signed authenticated choice only: no caller state, invalid requests, replay or burst', async t => {
  let calls = 0
  const { key, port } = await bridge(t, chatGptProvider({
    getSession: async () => ({ status: 'connected', sharing: true }),
    streamResponse: async ({ input, model, instructions }) => {
      calls++
      assert.equal(model, 'test-model')
      assert.match(instructions, /exact ID only/)
      assert.deepEqual(input, [{ role: 'user', content: JSON.stringify(topic) }])
      assert.deepEqual(Object.keys(JSON.parse(input[0].content)).sort(), ['choices', 'id', 'title'])
      assert.equal(input[0].content.includes(owner), false)
      return { text: topic.choices[1].id }
    },
  }, 'test-model'))
  assert.equal((await send(port, signed(randomBytes(32), topic.id).body))[0], 403)
  assert.equal((await send(port, signed(key, topic.id, { lag: 90 }).body))[0], 403)
  assert.equal((await send(port, signed(key, 'unknown_topic').body))[0], 204)
  const allowed = signed(key, topic.id)
  assert.equal((await send(port, allowed.body, { origin: 'https://example.test' }))[0], 400)
  assert.equal((await send(port, allowed.body + 'raw text'))[0], 403)
  assert.equal((await send(port, 'x'.repeat(190)))[0], 400)
  assert.equal(calls, 0)
  const [status, response] = await send(port, allowed.body)
  const id = topic.choices[1].id
  assert.equal(status, 200)
  assert.equal(response, `${id}\n${sign(`chepukha-response-v1\n${allowed.nonce}\n${topic.id}\n${id}\n`, key)}\n`)
  assert.equal((await send(port, allowed.body))[0], 429)
  assert.equal((await send(port, signed(key, topic.id).body))[0], 429)
  assert.equal(calls, 1)
})

test('a late optional provider cannot inject new text or leave its request unbounded', async t => {
  let aborted = false
  const { key, port } = await bridge(t, (value, { signal }) => new Promise(resolve => {
    assert.equal(value, topic)
    signal.addEventListener('abort', () => { aborted = true; resolve('new recipe') }, { once: true })
  }), 20)
  assert.deepEqual(await send(port, signed(key, topic.id).body), [204, ''])
  assert.equal(aborted, true)
})

test('RAG projects only the named stage and not quest/item/provenance metadata', async () => {
  const [stage] = parseRag({ schema: 1, stages: [{ id: 'factory-1', title: 'Цех',
    hints: ['First fixed hint.', 'Second fixed hint.'], questId: 'private-id', item: 'not sent',
    requires: ['not sent'], inventory: { metadata: 'not sent' }, sources: ['not sent'],
  }], routes: [{ id: 'other', stages: ['not sent'] }] })
  assert.equal(stage.id, 'rag_factory-1')
  const provider = chatGptProvider({ getSession: async () => ({ status: 'connected', sharing: true }),
    streamResponse: async ({ input }) => {
      assert.equal(input[0].content, JSON.stringify(stage))
      assert.doesNotMatch(input[0].content, /private-id|not sent|inventory|questId|sources|routes/)
      return { text: stage.choices[1].id }
    },
  }, 'test-model')
  assert.equal(await provider(stage, { signal: new AbortController().signal }), stage.choices[1].id)
})

test('ordinary live default is exact account-listed Luna; no invented name or silent substitution', () => {
  const absent = [{ slug: 'gpt-6.2-sol' }, { slug: 'gpt-5.6-luna' }, { slug: 'gpt-6-luna\n' }, null]
  assert.deepEqual(catalogSlugs(absent), ['gpt-6.2-sol', 'gpt-5.6-luna'])
  assert.equal(selectCatalogModel(absent), null)
  assert.equal(selectCatalogModel(absent, 'invented-id'), null)
  assert.equal(selectCatalogModel(absent, 'gpt-6.2-sol'), 'gpt-6.2-sol')
  assert.equal(selectCatalogModel([...absent, { slug: DEFAULT_LIVE_MODEL }]), 'gpt-6-luna')
})

const classes = process.env.CHEPUKHA_TEST_CLASSES
const java = process.env.JAVA ?? 'java'
async function javaTest(dir, mode, selected = topic) {
  await exec(java, ['-Dhttp.proxyHost=localhost', '-Dhttp.proxyPort=1', '-Dhttp.nonProxyHosts=',
    '-cp', classes, 'net.ironhorizon.titi.ai.LiveHintAdvisorTest', dir, mode, selected.id,
    selected.choices[0].text, selected.choices[1].text], { timeout: 8500 })
}

const writePair = (dir, { port, key }) => writeFile(join(dir, '.env.chepukha-live'),
  `chepukha-loopback-v1\n${port}\n${owner}\n${key.toString('hex')}\n`, { flag: 'wx', mode: 0o600 })

test('Java 21 fallback by default and signed live production bridge with fake provider', { skip: !classes }, async t => {
  const dir = await config(t)
  await javaTest(dir, 'disabled')
  let calls = 0
  const pairing = await bridge(t, async value => { calls++; return value.choices[1].id })
  await writePair(dir, pairing)
  if (process.platform !== 'win32') {
    const file = join(dir, '.env.chepukha-live')
    await chmod(file, 0o644)
    await javaTest(dir, 'disabled')
    await chmod(file, 0o600)
  }
  await javaTest(dir, 'live')
  assert.equal(calls, 1)
})

test('Java 21 sends an actual packaged RAG stage and accepts only its exact trusted text', { skip: !classes }, async t => {
  const dir = await config(t)
  const actual = guide.find(value => value.id.startsWith('rag_') && value.choices.length >= 2)
  assert.ok(actual)
  let calls = 0
  const pairing = await bridge(t, async value => {
    assert.equal(value, actual)
    calls++
    return value.choices[1].id
  })
  await writePair(dir, pairing)
  await javaTest(dir, 'live', actual)
  assert.equal(calls, 1)
})

test('Java 21 cancellation aborts the real loopback exchange and mock model', { skip: !classes }, async t => {
  const dir = await config(t)
  let canceled
  let started
  const stop = new Promise(resolve => { canceled = resolve })
  const pairing = await bridge(t, (value, { signal }) => new Promise(resolve => {
    started = performance.now()
    signal.addEventListener('abort', () => { canceled(performance.now()); resolve(value.choices[1].id) })
    void writeFile(join(dir, 'mock-stream-started'), '')
  }))
  await writePair(dir, pairing)
  await javaTest(dir, 'cancel')
  let wait
  try {
    const observed = await Promise.race([stop, new Promise(resolve => { wait = setTimeout(() => resolve(0), 1800) })])
    assert.ok(observed >= started && observed - started < 2500, 'the companion observed the cancellation')
  } finally {
    clearTimeout(wait)
  }
})

test('Java 21 rejects unsupported wire output, forged signatures, redirects, stale choices and hung peers', { skip: !classes }, async t => {
  const key = randomBytes(32)
  let calls = 0
  const responses = ['forged', 'redirect', 'stale', 'oversize', 'hung']
  const server = createServer(async (req, res) => {
    const mode = responses[calls++]
    if (mode === 'hung') return
    if (mode === 'redirect') { res.writeHead(302, { location: '/must-not-visit' }).end(); return }
    let raw = ''
    for await (const chunk of req) raw += chunk.toString('ascii')
    const nonce = raw.split('\n')[2]
    const id = mode === 'stale' ? 'h_0000000000000000' : topic.choices[1].id
    const tag = mode === 'forged' ? '0'.repeat(64) : sign(`chepukha-response-v1\n${nonce}\n${topic.id}\n${id}\n`, key)
    const body = mode === 'oversize' ? 'x'.repeat(1000) : `${id}\n${tag}\n`
    res.writeHead(200, { 'content-type': 'text/plain', 'content-length': body.length, connection: 'close' }).end(body)
  })
  await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
  t.after(() => {
    const closed = new Promise(resolve => server.close(resolve))
    server.closeAllConnections()
    return closed
  })
  const dir = await config(t)
  await writePair(dir, { port: server.address().port, key })
  for (const mode of responses) await javaTest(dir, mode)
  assert.equal(calls, responses.length)
})
