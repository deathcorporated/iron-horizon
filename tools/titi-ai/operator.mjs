// Intentionally never loaded by Minecraft. Run in the owner's desktop session.
import { app, safeStorage, shell } from 'electron'
import { isAbsolute, join } from 'node:path'
import { pathToFileURL } from 'node:url'
import { catalogSlugs, chatGptProvider, chooseHint, DEFAULT_LIVE_MODEL, findTopic, loadGuide,
  savePreference, selectCatalogModel } from './advisor.mjs'
import { operatorClient } from './devkit.mjs'
import { readPairing, startHintBridge } from './live-bridge.mjs'

const usage = 'Чепуха · локальный инструмент владельца: <DevKit> sign-in|status|models|disconnect\n' +
  'Или: <DevKit> suggest <тема> <модель> [<папка config>]\n' +
  'Живые подсказки: <DevKit> serve <папка config на этом компьютере> [--model <ID из списка>]\n' +
  'Без ChatGPT: node tools/titi-ai/preview.mjs'
const appName = 'Iron Horizon Chepukha'
const usageUrl = 'https://chatgpt.com/settings/usage'

app.setName(appName)
if (process.platform !== 'win32') process.umask(0o077)

async function main() {
  const [kit, action, ...args] = process.argv.slice(app.isPackaged ? 1 : 2)
  let topic
  const serving = action === 'serve' && (args.length === 1 || (args.length === 3 && args[1] === '--model'))
  if (action === 'suggest' && args.length >= 2 && args.length <= 3) {
    topic = findTopic(await loadGuide(), args[0])
    if (!topic) throw new Error('topic')
  } else if (!serving && (!['sign-in', 'status', 'models', 'disconnect'].includes(action) || args.length)) {
    console.log(usage)
    return 0
  }
  if (!app.requestSingleInstanceLock()) {
    console.error('Утилита уже запущена. Остановите её перед сменой модели или аккаунта.')
    return 1
  }
  await app.whenReady()
  let client
  try {
    if (!kit || !isAbsolute(kit)) throw new Error('devkit')
    const sdk = await import(pathToFileURL(join(kit, 'packages/local/dist/index.js')).href)
    client = operatorClient({
      createChatGPT: sdk.createChatGPT,
      safeStorage,
      storageDir: join(app.getPath('appData'), 'iron-horizon-chepukha-siwc'),
      openExternal: url => shell.openExternal(url),
      platform: process.platform,
    })
  } catch {
    if (!topic) {
      console.error('Нет собранного официального DevKit или защищённого хранилища. См. README.')
      return 1
    }
  }
  if (topic) {
    let provider
    try {
      const catalog = client && await client.listModels({ signal: AbortSignal.timeout(4500) })
      const model = selectCatalogModel(catalog, args[1])
      if (model) provider = chatGptProvider(client, model)
    } catch {
      // An invalid local model choice is no reason to lose the book hint.
    }
    const run = chooseHint(topic, { provider })
    try {
      const choice = await run.outcome
      console.log(choice.source === 'chatgpt'
        ? 'Выбор из книги с планом ChatGPT:'
        : 'Источник: книга сборки. ChatGPT не выбран или не ответил.')
      console.log(choice.text)
      if (args[2] && choice.source === 'chatgpt') {
        const path = await savePreference(args[2], topic, choice)
        console.log('Сохранён ID предпочтения: ' + path)
      }
    } finally {
      // The book result is delivered promptly, but don't interrupt a rotation
      // that the DevKit is already persisting securely.
      await run.drained
    }
    return 0
  }
  if (action === 'disconnect') {
    await client.disconnect()
    console.log('Готово. Управление доступом: ' + usageUrl)
    return 0
  }
  if (action === 'sign-in') {
    console.log('Продолжите в браузере: вход через ChatGPT.')
    await client.signIn()
  }
  const session = await client.getSession()
  if (session.status !== 'connected' || session.sharing !== true) {
    console.log('План ChatGPT не подключён для подсказок. Доступна локальная книга.')
    return serving ? 1 : 0
  }
  console.log('Используется план ChatGPT. Управление расходом: ' + usageUrl)
  if (serving) {
    const [pairing, guide, catalog] = await Promise.all([readPairing(args[0]), loadGuide({ includeRag: true }),
      client.listModels({ signal: AbortSignal.timeout(4500) })])
    const model = selectCatalogModel(catalog, args[2] ?? DEFAULT_LIVE_MODEL)
    if (!model) {
      console.log('Выбранной модели нет в каталоге этого аккаунта. Чепуха остаётся на локальных подсказках.')
      return 1
    }
    const provider = chatGptProvider(client, model)
    const bridge = await startHintBridge({ pairing, guide, provider })
    console.log(`Чепуха готова: ${model} доступна только сопряжённому игроку. Ctrl+C для остановки.`)
    try {
      await new Promise((resolve, reject) => {
        process.once('SIGINT', resolve)
        process.once('SIGTERM', resolve)
        bridge.server.once('error', reject)
      })
    } finally {
      await bridge.close()
    }
  } else if (action === 'models') {
    const models = await client.listModels({ signal: AbortSignal.timeout(5000) })
    for (const slug of catalogSlugs(models)) console.log(slug)
  }
  return 0
}

try {
  const status = await main()
  await app.whenReady()
  app.exit(status)
} catch {
  console.error('Операция не выполнена. Для подсказок без сети используйте локальную книгу.')
  await app.whenReady()
  app.exit(1)
}
