# Android runtime and local review

Reviewed December 14, 2026. The JVM modules run inside the app process. They implement a bounded model → tools → model loop. The caller supplies the model, approved tools, context, lifecycle and session persistence.

## Public Codex compatibility

Inspected [openai/codex](https://github.com/openai/codex/tree/9abdaac471c7b6ffee86709c7b7a2aba2e576ca8/codex-rs) through GitHub. The source is [Apache-2.0](https://github.com/openai/codex/blob/main/LICENSE) with an upstream [NOTICE](https://github.com/openai/codex/blob/main/NOTICE). The compatible formats below are implemented independently in Kotlin. No upstream binary, Rust code or proprietary desktop UI is bundled.

* The public [plan protocol](https://github.com/openai/codex/blob/main/codex-rs/protocol/src/plan_tool.rs) and [schema](https://github.com/openai/codex/blob/main/codex-rs/core/src/tools/handlers/plan_spec.rs) define the update_plan checklist. Mobile accepts up to 24 steps and one active step. Plan mode separately restricts the runtime to read-only tools and sends planning instructions.
* [Patch parser](https://github.com/openai/codex/blob/main/codex-rs/apply-patch/src/parser.rs) defines the line markers for apply_codex_patch. The mobile subset supports one Update File operation, up to 32 ordered @@ hunks, unique exact matching and uniform LF or CRLF. All hunks validate in memory before writing. For file creation, deletion and literal replacements use write_file, delete_file and apply_patch respectively. No fuzzy matching, renames or multi-file transaction.
* The [multi-agent tool definitions](https://github.com/openai/codex/blob/main/codex-rs/core/src/tools/handlers/multi_agents_spec.rs) informed model selection. Mobile delegate_tasks accepts a batch of one to three workers. The host supplies eligible models. Dispatch requires network approval and can incur provider charges. Workers see their own task and a read-only project view, run up to five model turns and twelve tool calls each, and return results in request order. Cancelling the parent cancels its workers. No autonomous recursive delegation or persistent background processes.

## Execution and privacy

[App-specific storage](https://developer.android.com/training/data-storage/app-specific) keeps workspaces on internal storage. Uninstall removes these files. An undo baseline lives in a private sibling directory outside each checkout. The first write or file deletion since checkpoint captures the previous UTF-8 text or an absence marker. Restore rolls back one path. Checkpoint accepts the current files and clears undo data. Changes made outside Workspace are not tracked automatically. Keep separate backups of important projects.

[Android 10 execution rules](https://developer.android.com/about/versions/10/behavior-changes-10#execute-permission) restrict executing files from the writable app home directory. The terminal accepts only bounded command grammars, resolves project-relative operands, filters directory listings and invokes available system programs directly. It refuses arbitrary scripts, project executables, shell operators, unrecognized flags and links. Run help to see the command list. Availability and options vary by system image. Execution is capped at 15 seconds and 128 KiB of output. No dependency on root, Docker, Linux namespaces or Bubblewrap. A process shares the app's privileges, so unrestricted shell access would also expose app data.

The runtime defaults to read access. Other risks require an affirmative decision from the host. File reads and search results can be sent to the chosen provider. Filename filtering cannot identify every secret embedded in ordinary source files. Review the project and provider before enabling tools. Transport and tool exception bodies stay out of tool replies. Cancellation does not roll back prior edits.

## Context and tests

Bounded history drops old user turns and keeps call/result groups together. For long completed turns it can retain only the prompt and conclusion. The character budget includes text, arguments and signatures. It excludes images and tool definitions and is independent of the provider context window. AgentResult sums reported token usage for the parent. Worker counts are reported separately on completion. Missing usage stays zero.

Run `./gradlew :core:test :workspace:test` using the project wrapper. CoordinationTest covers policy enforcement, isolated contexts, concurrency, cancellation, plan validation and failure reporting. LocalReviewTest exercises persistence, restoration, destructive action gating, patch atomicity and terminal listings. These JVM tests use scripted providers and do not verify a device, network API, Android permissions or UI.
