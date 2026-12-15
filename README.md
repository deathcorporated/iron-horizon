# Iron Horizon

**Minecraft Java 1.21.1 · NeoForge 21.1.268 · Java 21 · бета**

Постройте завод с друзьями. Один цех штампует детали Create, второй плавит сталь Immersive Engineering, третий поставляет моторы GregTech. Вместе они выпускают первые сервоприводы. Дальше можно собрать дирижабль, построить космодром или дойти до слитка бесконечности.

[Сайт и установка](https://deathcorporated.github.io/iron-horizon/) · [Карта производства](https://deathcorporated.github.io/iron-horizon/roadmap.html) · [Релизы](https://github.com/deathcorporated/iron-horizon/releases/latest) · [Сервер и состав сборки](sborka/README.md)

![Завод и дирижабль в горах](docs/assets/horizon.png)

В ветке main исправлены подсказки и связи в книге квестов, проверка конфигов и выбор папки профиля. Загружаемые файлы Beta 1 сохраняют исходную версию. Для Beta 1 используйте чистый профиль с отдельным именем. [Исправления квестов для Beta 1 и инструкция](https://deathcorporated.github.io/iron-horizon/#quests) доступны отдельно.

## Как запустить

Выберите один способ. Создавайте отдельный игровой профиль. Для игры выделите 6–8 ГиБ оперативной памяти и оставьте запас системе. На сервере должен быть тот же выпуск. В новом мире нажмите **F8** для открытия карты производства.

- **Modrinth App**. Импортируйте [Iron-Horizon.mrpack](https://github.com/deathcorporated/iron-horizon/releases/latest/download/Iron-Horizon.mrpack) из файла. Манифест содержит прямые ссылки на Modrinth, CurseMaven и Maven разработчиков. Если лаунчер ограничивает внешние источники, используйте установщик в новом профиле.
- **CurseForge**. Импортируйте [ZIP](https://github.com/deathcorporated/iron-horizon/releases/latest/download/Iron-Horizon-CurseForge.zip) через Import. До первого запуска откройте папку профиля и запустите Iron-Horizon-Setup.jar. Укажите эту же папку. CurseForge загружает 12 файлов по ID, установщик дополняет их остальными файлами. Если лаунчер пропустил установщик, скачайте его отдельно.
- **Другой лаунчер**. Создайте чистый профиль NeoForge 21.1.268 для Minecraft 1.21.1, закройте игру и откройте [установщик](https://github.com/deathcorporated/iron-horizon/releases/latest/download/Iron-Horizon-Setup.jar) с Java 21. Выберите папку профиля, которая будет содержать mods и config. В терминале можно выполнить `java -jar Iron-Horizon-Setup.jar --install "/путь/к/профилю"`.
- **Выделенный сервер Linux**. Распакуйте [серверный комплект](https://github.com/deathcorporated/iron-horizon/releases/latest/download/Iron-Horizon-Server-Kit.zip). В папке sborka выполните `python3 build.py install`, ознакомьтесь с [EULA](https://aka.ms/MinecraftEULA) и при согласии измените server/eula.txt. Запуск через `bash start.sh`. Включён белый список.

Пакеты предназначены для импорта из файла. На площадках CurseForge и Modrinth сборка не публиковалась. Установщик сверяет SHA-512 и не изменяет несовпадающие моды. При сетевом сбое повторите запуск. Для проверки дистрибутивов в релизе есть SHA256SUMS.

## Сборка релиза

Нужны Python 3.11+, JDK 21 и Linux. Из корня репозитория выполните

```bash
python3 sborka/build.py install
python3 tools/release.py
python3 tools/check.py
```

Артефакты появятся в dist. Для проверки готовых архивов без запуска Java выполните `python3 tools/check.py --static` на той же версии исходников с подготовленным клиентом. Проверка имитирует импорт в отдельные временные профили с локальными файлами. Флаг `--online` дополнительно проверяет скачивание Entangled через установщик. Самостоятельно проверить импорт в официальных приложениях и совместное прохождение предстоит игрокам. В бете используется экспериментальная версия GregTech. Перед сменой версии сохраните копию мира.

Исходные файлы карты находятся в sborka/common/config/ftbquests/quests. Веб-справочник в docs/roadmap.html работает автономно. Скрипты KubeJS, рецепты и переводы находятся в sborka/kubejs. В репозитории и публичных релизах нет бинарных файлов сторонних модов. У каждого проекта сохраняются собственные условия использования. Неофициальная сборка Minecraft, не связанная с Mojang или Microsoft.
