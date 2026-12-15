import { createPairing } from './live-bridge.mjs'

const [config, ownerUuid, port, ...extra] = process.argv.slice(2)
try {
  if (extra.length) throw new Error('args')
  await createPairing(config, ownerUuid, port)
  console.log('Локальное сопряжение создано. Ключ в консоль не выводится.')
} catch {
  console.error('Сопряжение не создано. Формат: pair.mjs <существующая папка config> <UUID владельца> [порт 1024–65535]. Файл не заменяется.')
  process.exitCode = 1
}
