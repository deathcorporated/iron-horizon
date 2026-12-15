import { chooseHint, findTopic, loadGuide } from './advisor.mjs'

try {
  const guide = await loadGuide()
  const [id, ...extra] = process.argv.slice(2)
  if (!id && extra.length === 0) {
    console.log('Чепуха · подсказки из книги сборки (без сети)')
    for (const topic of guide) console.log(topic.id + '\t' + topic.title)
  } else {
    const topic = !extra.length && findTopic(guide, id)
    if (!topic) throw new Error('topic')
    const result = await chooseHint(topic).outcome
    console.log('Источник: книга сборки\n' + result.text)
  }
} catch {
  console.error('Укажите тему из локальной книги: node tools/titi-ai/preview.mjs')
  process.exitCode = 1
}
