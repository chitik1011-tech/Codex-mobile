# Ход работ

Снимок после PR #17 на `main` commit `99caaaf83bba7d94c14f8f58afb952398dadb6ff`.

## Подтверждённое

- Репозиторий [Codex-mobile](https://github.com/chitik1011-tech/Codex-mobile) содержит Kotlin/Compose приложение, разделённые core/providers/integrations/workspace/app модули и GitHub Actions.
- PR #17 подключил bounded sequential `AgentRuntime` к приложению и реальным workspace tools: list/read/search/write/patch/allowlisted run command. Запись/исполнение требуют подтверждения пользователя с показом аргументов; отмена работает через coroutine cancellation.
- Проекты открываются в app-private каталоге. UI поддерживает открытие/правку/сохранение файлов и ограниченный terminal runner. Ранее сохранённый активный проект восстанавливается после перезапуска.
- API keys и custom headers хранятся в AES/GCM через ключ AndroidKeyStore и DataStore.
- PR run [49407016083](https://github.com/chitik1011-tech/Codex-mobile/actions/runs/49407016083) и main run [49407416258](https://github.com/chitik1011-tech/Codex-mobile/actions/runs/49407416258) прошли architecture check, compile/unit tests, Android lint и debug APK assembly.
- Из main run загружен debug artifact `Codex-Mobile-debug`, ID `16814419395`, размер 17,280,131 bytes; его можно получить через [Actions run 49407416258](https://github.com/chitik1011-tech/Codex-mobile/actions/runs/49407416258). Artifact доступен до 2027-03-14.
- В репозитории имеется отдельный [Security audit](https://github.com/chitik1011-tech/Codex-mobile/blob/main/SECURITY_AUDIT.md), обновлённый после интеграции Keystore и app-private Workspace.
- Проверены README и Apache-2.0 LICENSE репозитория [openai/codex](https://github.com/openai/codex). Это CLI-проект, а не Android-приложение. Код оригинального репозитория в этой итерации не копировался.

## Оставшиеся продуктовые пробелы

- Agent runtime ограничен последовательными tool calls; параллельные субагенты, отдельные provider budgets и task queue отсутствуют.
- Filesystem доступен только к app-private workspace; Android SAF tree access и экспорт не подключены.
- Terminal исполняет только ограниченный список системных бинарников под UID приложения. Это не general Linux environment/build toolchain; наличие команд зависит от устройства.
- GitHub/MCP authentication, OAuth/device flow и реальные app-level вызовы ещё не подключены.
- Plugin settings существуют, но plugin execution не подключён.
- Сессии и настройки сохраняются в DataStore; Room, checkpoints и durable resume отсутствуют.
- Полная матрица провайдеров, моделей, протоколов, tool calling/reasoning/usage не завершена.
- Физическая установка APK и вызовы с реальными provider credentials не проверены.
- UI не является подтверждённой копией Codex Desktop 1:1.

## Следующие действия

1. Реализовать SAF, GitHub/MCP app flows и Room-backed history/checkpoints.
2. Добавить субагентов, budgets, retries/fallbacks и отдельные approvals.
3. Расширить provider contract tests и реализовать оставшиеся запрошенные протоколы по мере поддержки.
4. Установить APK на устройство и проверить реальные local/API workflows.
5. Продолжать отмечать только реально проверенные функции.

