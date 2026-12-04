---
name: clean-architecture
description: "Границы модулей Actron и размещение правил библиотеки: core, statechart, адаптеры, observability и debug tooling."
---

# Границы библиотеки

Core — механизм Store, его DSL и порты. Statechart добавляет свои правила поверх core.
Compose, logging, diagnostics и persistence потребителя — адаптеры; core не знает их типы.
Пакет `actron.logging` публикуется в `actron-statechart`: подключения явные,
сторонних logging SDK в зависимостях артефакта нет.
Time-travel — debug tooling; направление зависимости защищает `checkDebugGraph`.

Правило размещай у владельца данных. Не дублируй переход в UI и Store и не вводи
«универсальный repository/use case слой», если библиотека не решает такую задачу.
Общая логика остаётся в commonMain, платформенная — за текущим контрактом/expect-actual.
При рефакторинге сохраняй публичный API и ABI. При согласованном изменении API в бете
обновляй примеры, потребителей и API dumps без deprecated-алиасов.
Семантику ошибок и отмены, жизненный цикл и форматы записей не меняй попутно.
Новая публичная абстракция оправдана потребителем, а не желанием применить Clean Architecture.

Для выбора конкретных ответственностей читай
[high-cohesion-low-coupling](../high-cohesion-low-coupling/SKILL.md).
