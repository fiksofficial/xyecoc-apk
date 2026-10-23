# Уведомления о релизах в Telegram

Workflow `.github/workflows/telegram-release.yml` запускается при публикации
GitHub Release. Он ждёт до 15 минут файл `.apk` со статусом `uploaded` и ненулевым
размером, затем отправляет в канал `-1003948513317` название релиза, его описание
и кнопки скачивания APK / открытия релиза. Длинное описание сохраняется полностью
и разделяется на сообщения с учётом emoji и ограничения Telegram.

Токен хранится в GitHub Actions Secret `TELEGRAM_BOT_TOKEN`. В коде и APK токена
нет. Бот должен быть администратором канала с правом публикации сообщений.
Других секретов для работы workflow не требуется; `GITHUB_TOKEN` выдаёт GitHub.

Обычный выпуск: создать черновик релиза, заполнить описание изменений,
прикрепить APK, опубликовать релиз. Если файл загружается после публикации,
workflow дождётся завершения загрузки. При отсутствии APK уведомление не уходит,
а workflow завершается ошибкой.

Для повторного запуска после исправления проблемы есть Actions → Telegram
release announcement → Run workflow → `release_tag`. Повторный запуск уже
успешного уведомления отправит сообщение ещё раз. Автоматически workflow
подписан только на `published`, поэтому редактирование описания его не повторяет.

Если релиз создаёт другой workflow с `GITHUB_TOKEN`, событие публикации не
запустит новый workflow. В таком случае вызывать уведомление отдельной задачей
после загрузки APK:

```yaml
  notify:
    needs: upload
    uses: ./.github/workflows/telegram-release.yml
    with:
      release_tag: ${{ needs.upload.outputs.release_tag }}
    secrets: inherit
```

Workflow не собирает Android-приложение. Проверки проекта и скрипта выполняются
на сервере `81.177.136.77` согласно AGENTS.md.

Основания: [событие release](https://docs.github.com/en/actions/reference/workflows-and-actions/events-that-trigger-workflows#release),
[события от GITHUB_TOKEN](https://docs.github.com/en/actions/how-tos/write-workflows/choose-when-workflows-run/trigger-a-workflow#triggering-a-workflow-from-a-workflow),
[Telegram sendMessage](https://core.telegram.org/bots/api#sendmessage).
