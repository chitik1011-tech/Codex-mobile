# Рабочий ledger

Снимок после PR #17 на `main` commit `99caaaf83bba7d94c14f8f58afb952398dadb6ff`.

| Область | Статус | Следующий шаг |
|---|---|---|
| CI, architecture, compile/unit tests, lint, debug assembly | Main Actions run [49407416258](https://github.com/chitik1011-tech/Codex-mobile/actions/runs/49407416258) прошёл перечисленные проверки на `99caaaf`. | Сохранять зелёные проверки на всех изменениях. |
| Provider chat и secret storage | OpenAI-compatible/Anthropic/Gemini адаптеры реализованы в отдельном модуле; app streaming plain-text flow и AES/GCM + AndroidKeyStore/DataStore привязаны к профилю. | Добавить мок-серверные contract tests и проверить на устройстве; расширить протоколы и capability handling. |
| Agent runtime | PR #17 подключил bounded sequential runtime к app, отмену, event streaming и реальные workspace tools. | Добавить восстановление/очередь/checkpoints, structured tool transcript и UX для ошибок/лимитов. |
| Workspace / editor / terminal | Работают в app-private каталоге проекта: список/чтение/поиск/запись/patch, редакторские вкладки и allowlist system commands. Проект повторно открывается после перезапуска. Это не общий Android filesystem и не Linux shell. | Реализовать SAF tree picker с безопасной работой через URI; добавить языковую подсветку и сохранение вкладок. |
| Approval policy | Read tools автоматические; write/execute требуют одноразового подтверждения с именем инструмента и args; read-only запрещает side effects. | Проверить поток на устройстве и добавить тесты для UI/policy edge cases. |
| GitHub и MCP | Библиотечные интеграции и сетевые ограничения есть; app auth, OAuth/device flow и сквозные вызовы не подключены. | Подключить UI credentials/consent, OAuth/device flow, операции GitHub и MCP tools. |
| Plugin manager | Существуют модели/компоненты конфигурации, но исполнение не доступно из app. | Связать установку/отключение/permissions и MCP transports с реальным PluginManager. |
| Субагенты | Параллельное выполнение и отдельная настройка провайдера на субагента отсутствуют. | Реализовать отдельный runtime/context/budget для каждого агента и проверять concurrency. |
| Persistence | Сессии и настройки сохраняются в DataStore; Room не внедрён, checkpoints и восстановление задач отсутствуют. | Определить Room schema/migration и добавить durable job state/checkpoints. |
| Provider/model matrix | Полный список запрошенных провайдеров, протоколов, параметров, OAuth и их возможностей не завершён. | Проверить каждый adapter на mocks и зафиксировать точные ограничения. |
| UI parity / устройство | Compose интерфейс нативный, но Codex Desktop 1:1 не достигнут и не проверен; APK не установлен на физическом устройстве. | Продолжать адаптацию с desktop reference и проверить APK на Android-устройстве. |

## Следующие шаги

1. Подключить SAF и сквозной GitHub/MCP workflow.
2. Добавить Room-backed sessions, checkpoints и безопасное восстановление задач.
3. Реализовать субагентов и провайдерную contract test matrix.
4. Установить main debug APK на Android и записать проверенные сценарии отдельно от CI.
5. Не считать зелёный CI подтверждением функций, которые не подключены к приложению или не проверены на устройстве.
