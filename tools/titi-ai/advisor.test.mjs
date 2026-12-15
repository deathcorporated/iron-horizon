import assert from 'node:assert/strict'
import { mkdtemp, readFile, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import test from 'node:test'
import {
  cacheName, chatGptProvider, chooseHint, findTopic, hintId,
  loadGuide, parseGuide, savePreference,
} from './advisor.mjs'
import { operatorClient } from './devkit.mjs'

const first = 'Сначала откройте карту.'
const second = 'Проверьте рецепт в JEI.'
const [topic] = parseGuide([{ id: 'general', title: 'Карта', hints: [first, second] }])
const best = topic.choices[1]

test('real guide and offline default; no remote required for a single hint', async () => {
  assert.equal(hintId(first), 'h_bcf841d3e523dd70') // Java fixture matches.
  const guide = await loadGuide()
  assert.ok(findTopic(guide, 'servo_drive'))
  assert.equal((await chooseHint(topic).outcome).source, 'book')
  assert.equal((await chooseHint(topic).outcome).text, first)
  let called = 0
  const [one] = parseGuide([{ id: 'one', title: 'One', hints: [second] }])
  const result = await chooseHint(one, { provider() { called++; return best.id } }).outcome
  assert.equal(result.text, second)
  assert.equal(called, 0)
  for (const id of ['general\n', 'missing space', '']) {
    assert.throws(() => parseGuide([{ id, title: 'Topic', hints: [first] }]))
  }
})

test('valid selection requires ChatGPT plan grant and exact in-book ID', async () => {
  let requests = 0
  const client = {
    async getSession() { return { status: 'connected', sharing: false } },
    async streamResponse() { requests++ },
  }
  assert.equal((await chooseHint(topic, { provider: chatGptProvider(client, 'mock-model') }).outcome).text, first)
  assert.equal(requests, 0)
  client.getSession = async () => ({ status: 'connected', sharing: true })
  client.streamResponse = async ({ input, model, signal, onDelta }) => {
    requests++
    assert.equal(model, 'mock-model')
    assert.equal(input.length, 1)
    assert.deepEqual(JSON.parse(input[0].content), topic)
    assert.equal(signal.aborted, false)
    onDelta(best.id)
    return { text: best.id }
  }
  const accepted = await chooseHint(topic, { provider: chatGptProvider(client, 'mock-model') }).outcome
  assert.deepEqual(accepted, { ...best, source: 'chatgpt' })
  assert.equal(requests, 1)
  assert.throws(() => chatGptProvider(client, 'invalid\n'))
})

test('unknown, verbose, partial and failing responses keep the local hint', async () => {
  const choices = [
    () => 'h_0000000000000000',
    () => best.id + ' — untrusted commentary',
    () => ({}),
    () => { throw new Error('test failure') },
    (_topic, { onDelta }) => { onDelta(best.id); throw new Error('stream interrupted') },
    (_topic, { onDelta }) => { onDelta('x'.repeat(129)); return best.id },
  ]
  for (const provider of choices) {
    const run = chooseHint(topic, { provider })
    assert.equal((await run.outcome).text, first)
    await run.drained
  }
})

test('deadline returns the book and ignores a late but otherwise valid response', async () => {
  let signal
  let release
  const run = chooseHint(topic, {
    timeoutMs: 12,
    provider(_topic, opts) {
      signal = opts.signal
      return new Promise(resolve => { release = resolve })
    },
  })
  const answer = await run.outcome
  assert.equal(answer.source, 'book')
  assert.equal(signal.aborted, true)
  release(best.id)
  await run.drained
  assert.equal(await run.outcome, answer)
})

test('cache contains only allowed IDs and will not replace an existing file', async () => {
  const tmp = await mkdtemp(join(tmpdir(), 'titi-advice-'))
  try {
    await assert.rejects(savePreference(tmp, topic, await chooseHint(topic).outcome))
    const choice = await chooseHint(topic, { provider: () => best.id }).outcome
    const file = await savePreference(tmp, topic, choice)
    assert.equal(file, join(tmp, cacheName))
    assert.equal(await readFile(file, 'utf8'), 'ironhorizon-titi-advice-v1\ngeneral\th_73057fa6fed681e7\n')
    await assert.rejects(savePreference(tmp, topic, choice), { code: 'EEXIST' })
  } finally {
    await rm(tmp, { recursive: true, force: true })
  }
})

test('operator bridge requires a strong local keyring; browser stays on official authorization', () => {
  let opened
  let factoryCalls = 0
  const options = {
    createChatGPT: config => { factoryCalls++; return config },
    storageDir: '/fixture/never-used',
    openExternal: url => { opened = url },
    platform: 'linux',
    safeStorage: {
      isEncryptionAvailable: () => true,
      getSelectedStorageBackend: () => 'basic_text',
    },
  }
  assert.throws(() => operatorClient(options))
  assert.equal(factoryCalls, 0)
  options.safeStorage.getSelectedStorageBackend = () => 'gnome-libsecret'
  const cfg = operatorClient(options)
  assert.equal(cfg.redirectPort, 0)
  assert.equal(cfg.sendHostId, true)
  assert.equal(cfg.credentialEncryption.isAvailable(), true)
  assert.throws(() => cfg.openBrowser('https://example.invalid/api/accounts/authorize'))
  assert.throws(() => cfg.openBrowser('https://auth.openai.com/something-else'))
  assert.equal(opened, undefined)
  cfg.openBrowser('https://auth.openai.com/api/accounts/authorize')
  assert.equal(opened, 'https://auth.openai.com/api/accounts/authorize')
})
