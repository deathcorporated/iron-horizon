# Iron Horizon

**Minecraft Java 1.21.1 · NeoForge 21.1.268 · Java 21 · бета**

Постройте завод с друзьями. Один цех штампует детали Create, второй плавит сталь Immersive Engineering, третий поставляет моторы GregTech. Вместе они выпускают первые сервоприводы. Дальше можно собрать дирижабль, построить космодром или дойти до слитка бесконечности.

[Сайт и установка](https://deathcorporated.github.io/iron-horizon/) · [Карта производства](https://deathcorporated.github.io/iron-horizon/roadmap.html) · [Релизы](https://github.com/deathcorporated/iron-horizon/releases/latest) · [Сервер и состав сборки](sborka/README.md)

![Завод и дирижабль в горах](docs/assets/horizon.png)

Ссылки на скачивание ниже ведут на исходный выпуск **1.0.0 Beta 1**. Исправления в исходниках не меняют уже опубликованные файлы. Для Beta 1 отдельно доступно [обновление книги квестов с инструкцией](https://deathcorporated.github.io/iron-horizon/#quests). Чтобы получить установщик с остальными исправлениями, соберите его из исходников по инструкции ниже.

## Как запустить Beta 1

Выберите один способ. Создавайте отдельный игровой профиль. Для игры выделите 6–8 ГиБ оперативной памяти и оставьте запас системе. На сервере должен быть тот же выпуск. В новом мире нажмите **F8** для открытия карты производства.

- **Modrinth App**. Импортируйте [Iron-Horizon.mrpack](https://github.com/deathcorporated/iron-horizon/releases/download/v1.0.0-beta.1/Iron-Horizon.mrpack) из файла. Манифест содержит прямые ссылки на Modrinth, CurseMaven и Maven разработчиков. Если лаунчер ограничивает внешние источники, используйте установщик в новом профиле.
- **CurseForge**. Импортируйте [ZIP](https://github.com/deathcorporated/iron-horizon/releases/download/v1.0.0-beta.1/Iron-Horizon-CurseForge.zip) через Import. До первого запуска откройте папку профиля и запустите Iron-Horizon-Setup.jar. Укажите эту же папку. CurseForge загружает 12 файлов по ID, установщик дополняет их остальными файлами. Если лаунчер пропустил установщик, скачайте его отдельно. Установщик Beta 1 отклоняет папку с именем `.minecraft` даже внутри отдельного экземпляра. Если лаунчер не позволяет назначить другую игровую папку, воспользуйтесь другим способом установки.
- **Другой лаунчер**. Создайте чистый профиль NeoForge 21.1.268 для Minecraft 1.21.1, закройте игру и откройте [установщик](https://github.com/deathcorporated/iron-horizon/releases/download/v1.0.0-beta.1/Iron-Horizon-Setup.jar) с Java 21. Выберите папку профиля, которая будет содержать mods и config. В терминале можно выполнить `java -jar Iron-Horizon-Setup.jar --install "/путь/к/профилю"`.
- **Выделенный сервер Linux**. Установите Java 21 и Python 3.11+. Перед установкой проверьте версии командами `java -version` и `python3 --version`. Распакуйте [серверный комплект](https://github.com/deathcorporated/iron-horizon/releases/download/v1.0.0-beta.1/Iron-Horizon-Server-Kit.zip). В папке sborka выполните `python3 build.py install`, ознакомьтесь с [EULA](https://aka.ms/MinecraftEULA) и при согласии укажите `eula=true` в `server/eula.txt`. Запуск через `bash start.sh`. Включён белый список: добавьте игроков командой `whitelist add Ник` в консоли сервера.

Пакеты предназначены для импорта из файла. На площадках CurseForge и Modrinth сборка не публиковалась. Установщик сверяет SHA-512 и не изменяет несовпадающие моды. При сетевом сбое повторите запуск. На Linux скачайте [SHA256SUMS](https://github.com/deathcorporated/iron-horizon/releases/download/v1.0.0-beta.1/SHA256SUMS) и в папке загрузки выполните `sha256sum --check --ignore-missing SHA256SUMS`. У скачанного файла должно появиться `OK`.

## Сборка релиза

Нужны Python 3.11+, JDK 21 и Linux. Без загрузки модов можно проверить карту и архив исправлений командой `python3 tools/quests.py`, а также выполнить регрессионные тесты: `python3 -m unittest discover -s tools`.

Команда `python3 tools/release.py --setup-only` создаёт `dist/standalone/Iron-Horizon-Setup.jar` и `SHA256SUMS` из lock-файла и файлов профиля. Проверьте этот JAR командой `python3 tools/check.py --setup-only`. Эти команды не скачивают моды и не заменяют полную проверку релиза.

Для полной сборки из корня репозитория выполните:

```bash
python3 sborka/build.py install
python3 tools/release.py
python3 tools/check.py
```

Артефакты появятся в `dist/`. Локальные архивы могут иметь те же имена и версию в манифесте, что и Beta 1, но содержат текущие файлы из исходников. Проверяйте их по `SHA256SUMS` из той же папки, а не по суммам с GitHub. Для проверки готовых архивов без запуска Java выполните `python3 tools/check.py --static` на той же версии исходников с подготовленным клиентом. Проверка имитирует импорт в отдельные временные профили с локальными файлами. Флаг `--online` дополнительно проверяет скачивание Entangled через установщик. Самостоятельно проверить импорт в официальных приложениях и совместное прохождение предстоит игрокам. В бете используется экспериментальная версия GregTech. Перед сменой версии сохраните копию мира.

Исходные файлы карты находятся в sborka/common/config/ftbquests/quests. Веб-справочник в docs/roadmap.html работает автономно. Скрипты KubeJS, рецепты и переводы находятся в sborka/kubejs. В репозитории и публичных релизах нет бинарных файлов сторонних модов. У каждого проекта сохраняются собственные условия использования. Неофициальная сборка Minecraft, не связанная с Mojang или Microsoft.
