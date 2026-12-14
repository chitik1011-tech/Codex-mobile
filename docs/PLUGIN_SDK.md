# Расширения Codex Mobile

## Установка через MCP

1. Добавьте уникальный ID сервера, например docs, и адрес HTTPS без параметров или данных авторизации. На этом устройстве допускается loopback HTTP, если его разрешает конфигурация Android. Для приватного сервера сохраните Bearer-токен в отдельном поле.
2. Включите сервер и запросите список инструментов. Выберите разрешённые имена. Пустой список блокирует вызовы.
3. Вызовите выбранный инструмент с JSON `{"describe":true}` для просмотра схемы. Для исполнения передайте `{"arguments":{"query":"example"}}`. Проверьте имя назначения и аргументы перед подтверждением. Ответ сервера может содержать недоверенный текст.
4. Выключите или удалите сервер для отзыва доступа. Для переноса конфигурации экспортируйте JSON. Токены хранятся отдельно. Проверьте адреса после импорта, прежде чем разрешить соединения.

Пример конфигурации без ключей

```json
{"githubEnabled":true,"githubWrite":false,"gitEnabled":true,"servers":[{"id":"docs","url":"https://example.org/mcp","enabled":false,"allowedTools":["lookup"]}]}
```

Поддерживается Streamable HTTP с ответами JSON и SSE. Клиент обрабатывает initialize, notifications/initialized, tools/list и tools/call. Версии протокола 2025-03-26, 2025-06-18 и 2025-11-25. Внешние бинарники, stdio, устаревший HTTP+SSE с отдельным endpoint и запросы сервера на доступ к локальным ресурсам не поддерживаются. Регистрация новых инструментов происходит по именам из списка разрешений, описание от сервера не добавляется в системные инструкции.

## GitHub и Git

Используйте fine-grained PAT с доступом к выбранным репозиториям и нужным операциям. Для Device Flow зарегистрируйте своё приложение GitHub с включённым Device Flow, введите Client ID и откройте страницу подтверждения. Объём доступа токена зависит от выбранных прав. Операции записи требуют дополнительного разрешения в приложении.

| Инструмент | Аргументы и действия |
|---|---|
| github_read | action со значением repos, branches, files, issues, issue, pulls, diff, runs, jobs или artifacts. Для всех кроме repos укажите repo в виде owner/name. Для issue, diff, jobs требуется id, для files доступны branch и path. Для списков используйте page. |
| github_write | create_repo с name создаёт приватный репозиторий. put_file принимает repo, branch, path, message, content и sha для замены. branch и merge работают с branch и base. pull_request дополнительно принимает title и body. create_issue требует repo и title. |
| github_artifact | repo и числовой id. Скачивает архив до 256 МиБ в рабочую папку без распаковки. |
| git_clone | repo и branch обязательны для всех git_* операций. Откройте новый пустой проект. |
| git_fetch, git_pull | Получить индекс удалённой версии, обновить проект. При конфликте задайте resolutions, например `{"README.md":"ours","notes.txt":"theirs"}`. Сохраните локальную версию через ours и при необходимости объедините изменения в редакторе. |
| git_commit, git_push | Явно укажите paths как массив и message для коммита. Содержимое передаётся на GitHub при git_commit. git_push передвигает ссылку ветки с force=false. |

Git реализован поверх GitHub Git Data API для одной ветки на проект. Индекс хранится отдельно от файлов. Локальной базы .git и полного офлайн-репозитория нет. Лимиты составляют 2000 файлов, 4 МБ на файл, 64 МБ на проект и 50 путей на один коммит. Git LFS, подмодули, символьные ссылки и автоматический rebase не поддерживаются. При отклонённом push создайте отдельный проект с актуальной копией и перенесите свои изменения. Перед публикацией проверяйте содержимое файлов, включая возможные секреты.

## Поиск и HTTP

Для поиска настройте URL провайдера, который принимает GET с параметром q и возвращает JSON. Токен передаётся только выбранному провайдеру в заголовке Authorization по схеме Bearer. Общий http_get работает по HTTPS без авторизации и автоматических переходов.

## Нативные инструменты

Реализуйте dev.codex.core.Tool в модуле расширений. Зарегистрируйте экземпляр в PluginManager.tools() под проверкой флага разрешения. Укажите уникальное имя, непустое описание, JSON Schema объекта и уровень риска. Чтение локальных файлов обозначайте READ, запись WRITE, исполнение команд EXECUTE, сетевые запросы NETWORK. Потенциально разрушительным и удалённым операциям с побочными эффектами назначайте DESTRUCTIVE. Проверяйте аргументы в run, ограничивайте объём результата и отменяйте сетевой запрос вместе с корутиной. Каждый новый встроенный инструмент требует пересборки приложения.

```kotlin
class ProjectList(private val names: () -> List<String>) : Tool {
    override val spec = ToolSpec("project_list", "List projects", buildJsonObject {
        put("type", "object")
        putJsonObject("properties") {}
        put("additionalProperties", false)
    }, Risk.READ)
    override suspend fun run(args: JsonObject): String {
        require(args.isEmpty())
        return names().take(100).joinToString("\n")
    }
}
```

Официальные спецификации

- [GitHub Git Data](https://docs.github.com/en/rest/git)
- [GitHub OAuth Device Flow](https://docs.github.com/en/apps/oauth-apps/building-oauth-apps/authorizing-oauth-apps#device-flow)
- [MCP Streamable HTTP](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports)
