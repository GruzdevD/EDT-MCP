# Серверная приёмка этапа 2

Стенд поднят 2 декабря 2026 года на отдельной копии Windows EDT. HTTP-клиенты работали из каталогов без checkout. `tools/list` проверял отсутствие `git`. Для ручного и автономного сценариев использованы разные worktree и разные changes. Публикация проверяется в отдельном локальном bare-репозитории. URL на зарезервированном домене `committee.fixture.invalid` служит тестовой координатой. Проверку настоящей интеграции с Confluence и GitLab проводит владелец харнесса.

**Серверный этап 1 — [PASS](acceptance-stage-1.md). Серверный этап 2 — PASS.** Результаты получены 2 декабря 2026 года после прохождения 9.1–9.3 и независимого финального ревью.

## Ручной committee-сценарий 9.1

| Поле | Наблюдение |
|---|---|
| Маршрут | `app`, `refs/heads/stage2-manual`, `umfo-14815-manual` |
| Начало | Preflight `clear`, правила ignore добавлены. Полученная другим клиентом ревизия cache `fad46542e00cd90db26fa881c4a540b88e53517e70f107b17934a73d6acc6b6e` совпала с исходной. |
| Исследование | Другой клиент нашёл намерение `96b697ee-d1e2-4d3b-b747-b5487c264a22`, повторил create и прочитал `explore-summary.md` перед первой записью proposal. Digest материала `ae398aff73edce1448598bbf5a6c0fa41f14f664cf0624e0527029952665e3f1`. |
| Design | Committee-причина `committee approved`, commit `a0f373024ad61daa2ab9fa39ae4f6d2ddd2ee2ca`. Чтение preview подтвердило design blob `5aeecadf9cd96007535b5013e618806b33a7c18c`. |
| Build | Гейт `ae30469c-8f65-4e10-bb9c-623cf4565a94` зафиксировал весь разрешённый периметр. После append старый зелёный план `11d5a76c-ef69-4844-84a5-a4edb64073c9` вернул stale. План `b3e0549e-c672-4b94-9dd7-49ac18fa91c4` и YAxUnit job `d17aaadf-0603-49c0-9df8-005b43b05ba7` подтвердили build SHA `71da5982348ef40d6ed62a035d6cbe22fac0bd81`. |
| Предварительный архив | Клиент прочитал будущий журнал и base spec плана `164d472b-b06f-4cf2-a211-99de808ed2e8`. URL отсутствовал в предварительном журнале. |
| Окончательная валидация | Plan `78cfc58e-0e26-460f-a32b-6f401d5f1f44`, receipt `4973ff7e82050ef6e1c1472ea9992cf0f68f394e09063e7b7c391bda154ac668`, journalRevision `1078bc44e84308e7a6b4ed8544875f7301bfe92bba4d1a3581d0476c040be2c8`, inputsDigest `ab5eff80ea841d01561657a7ccb93e95f0d6bb88b79d1bfe03e0f939ac089c01`. ExitCode исходного change и будущего basespec равен 0, списки issues пусты. |
| Архив | Один commit `b4dec953b2fbd041de06714064f1faffd6ca0750`, tree `3ce94ca7f3dcde070b07ea9622479bc00cd427ea`, parent `71da5982348ef40d6ed62a035d6cbe22fac0bd81`. |
| Наблюдение Git и режима | В Git сохранён URL из журнала, временные evidence отсутствуют. Чужой staged blob `f00a74c072fb6a9a3261977a57999db5e71806b6` остался в индексе. Auto-state отсутствует. Клиент не вызывал start и finish. |

Старый архивный план после append URL вернул stale. Подстановка его квитанции в окончательный planId получила отказ `Successful strict validation for this exact archive plan is required`. Git независимо подтвердил совпадение blob журнала `a3dfb225aceac8c02b71775d0bb1ad98441e980e`, URL [ручной фикстуры](https://committee.fixture.invalid/wiki/umfo-14815-manual) и ровно одного archive commit. Дополнительный `openspec validate --specs --strict` в worktree подтвердил 1 спецификацию без ошибок.

## Автономный сценарий 9.2

На повторном прогоне `auto2` клиент фиксировал привязку прямо на границах build и archive. На всех переходах совпали `runId=1cc06462-b108-4a6e-b92a-23e91174028c`, `generation=4f316ff8-9ecd-44b0-abc1-1947af7585a3` и после bind `changeId=umfo-14815-auto2`. Новый клиент получал маршрут, авторизацию и исходный ownerKey. Координаты прогона и событий он читал с сервера.

| Граница | Зафиксированные данные |
|---|---|
| Start и research | Ответ start события `e25dfcee-fe47-4be6-a78c-9467e9fe5e3c` отброшен. Чистый клиент восстановил прежний run и сохранённое намерение с create UUID `6f86858b-4eb9-4f28-badb-680e062090a0`. |
| Bind | Событие `b9587e39-185c-4544-9fd7-b65584615d53`, ревизия 3. `explore-summary.md` прочитан до proposal. |
| Design | Committee-причина `confluence page + committee required`, blob `0865953dda8ef3549c57f96676027c38683d9010`, commit `a73006cf50d8c0be29f3877fa49029f0509af27f`. |
| Design-stop | После отброшенного save и рестарта восстановлены `waitingForOwner`, профиль remote, четыре fixture role IDs, budget 100 calls/20 minutes и ревизия 5. Checkpoint digest `1eef579c55e67f293004df2e5cc10f74cd045c1178bad5a63ccedc87339dcf01`, handoff digest `3f754afdd8456a63e9e2f112d9e9eae2af8fa32e1779d8ce534ee987eb56ef54`. |
| Build | После решения владельца фикстуры завершён гейт `c681141b-0095-41fb-8331-6dafe5773b7c`. План `0dee2071-5f5a-4df4-aacb-e7d84b71a110` и PASSED job `5fe4cf4b-176e-442e-be6e-cfca5fe56a10` подтвердили `9cf6b50b22962773cdc67f5602425d0774302f1c`, tree `8eb8e5c3be16e8fe4c8a35b04decb7e85ea39d13`. Тот же run записал ревизию 7 с checkpoint digest `5beebf0a3d1964c25a3b6b72bf0702bbae5eae95c4cbc142c59a32f082aac0f3` и прежним handoff. |
| Archive | План `1cf7ec55-b9a9-4959-9957-6318cb4173df`, validationReceiptId `61a2e3dd5b590cc49fe4cffb173934c1e7bbd96a6372e91beacc7fc8c904d60f`, journalRevision `4131b9fa5655651d834514196c118310f18d1b9593eb71e3449f51b8c8c703c5`, inputsDigest `3dc0a7d7a3685249027ec5180b4bbadaeb12eafac71d21a57900eaeb8d6b1302`. Оба strict exitCode равны 0. После отброшенного confirm прочитана квитанция SHA `0c122c41fa282b3a309e0f53891691e510548ea9`, tree `c33d6739f3190c94eddba8f78b8c57d763882a6c`, parent равен build SHA. Тот же run записал ревизию 8 с checkpoint digest `1a886380f776f08c4521a7bfc41d097ebe5dbba8cda0060295c1bb27bb46e70f` и прежним handoff. |
| Push | После рестарта чистый клиент сверил archive SHA с checkpoint. Повтор после потерянного ответа push вернул `observedSha=0c122c41fa282b3a309e0f53891691e510548ea9`. Native Git подтвердил тот же bare ref. |
| Finish | После потери ответа и рестарта найден тот же `resultId=1cc06462-b108-4a6e-b92a-23e91174028c`, retainUntil `2026-12-09T09:14:46.221Z`. Отчёт содержит archive и observed SHA. Report digest `4f7bfbc5859b53de50828d2d8c27c4fab0dfa9574724f053045ec9644c633084`, assumptions digest `fe7c6914797bf8ada657fb7639a8f91d01fcd1c3b0436f70223310380f391ae6`, handoff совпадает с design-stop. |

Маршрут прогона `app`, `refs/heads/feature/UMFO-14815-stage2-auto2`, bare remote `acceptance`. Независимая проверка подтвердила один archive commit, перенесённый base spec, blob журнала `7053cc7413cced18164d4e38921ffb76d4dbe15a`, сохранённый staged blob `5cbf4d77f45f0113e7b03dbdb273ad1e5df79acc` и отсутствие временных evidence. `openspec validate --specs --strict` подтвердил 1 спецификацию без ошибок. SHA-256 итогового JSONL `70651ea686cdf18a877d5a85749ed8d7109ba19f607d87bcf034d6481f1b8306`.

## Профильные проверки

- Тринадцать Windows-тестов раздела 6 и ручных evidence проверили CAS проекта, лимиты 32/256 KiB, сохранность соседних ключей, эффективный ignore, блокировку отслеживаемого назначения, клонированный OpenSpec без каталога changes, идемпотентный create, ранний research, три committee-суффикса и раздельное право `contextBranches`. Дополнительно проверены Git index, HEAD, родительские gitlink и Windows-алиасы путей.
- Тринадцать Windows-тестов раздела 7 прошли с настоящим Git for Windows `mkdir.exe`. Удержание TxF-блокировки остановило локальное создание каталога. Проверены свежий start, local-wins, архивная ветка, CAS, повтор событий, исходные байты handoff и срок результата. Проверки ревью добавили подмену тикета, неизвестную привязку архива, поздний отзыв полномочий, сохранение раннего разрешённого результата после отзыва доступа к более поздним и откат операции при заполненном индексе квитанций.
- Восемь тестов раздела 8 выполнились с установленным OpenSpec CLI. Проверены ошибочные исходный change и будущий базис specs, чужая квитанция, смена URL/delta/base, нативное аварийное завершение и восстановление исходного SHA. Отложенный push через сутки и истечение на границе семи суток проверены внедрёнными часами. При проверке push использован настоящий bare-репозиторий.
- На финальных классах дополнительно пройдены 15 тестов с явно настроенными исполняемыми файлами OpenSpec и Git. В набор вошли discovery, status, instructions, исследование, design, archive, strict-валидация и публикация. Так проверены сценарии с CLI, которые штатный Maven запускает условно.
- На финальных классах отдельно прошли пять проверок рабочего снимка и две проверки ручных evidence. Подтверждены закрытый регистронезависимый корневой `OpenSpec`, доступность вложенного `sub/openspec` и откат записи evidence при конкурирующей блокировке Git ref.

## Негативные проверки 9.3

| Воздействие | Ожидание и фактический результат |
|---|---|
| Потеря ответа start | Чистый клиент нашёл тот же run `71405809-70a8-4aa2-8951-342cee332466` из события `8cd2653a-1cd5-4cd1-aab4-dc657c2b0202`. |
| Потеря ответа create | Чистый клиент нашёл сохранённое намерение и повторил его с исходным UUID. Один scaffold доступен для ранней записи research. |
| Потеря ответа bind | После перезапуска EDT на 18773 чистый клиент нашёл `47207f3b-c103-417c-acd9-0a49b4af0a2c`, change `umfo-14815-negative`, событие `24ae1af0-b05a-424e-8461-92bcb54a9b40`, поколение `c7cf3662-0e27-48dc-8d8e-629e676061f4`, ревизию 2 и исходный state digest `4f012e697eda67f190a494273896f7974c91170fcb109efcfbd64386ed738889`. Дополнительного bind не было. |
| Потеря ответа save | После рестарта считан checkpoint остановки на design с исходными role IDs, budgets и digest. Handoff совпал побайтно. |
| Потеря ответа archive confirm | Повторное чтение квитанции вернуло plan `7c9cce8f-5fd4-4b3d-b964-65f586641db5` и SHA `d1b8d69db9e71d7f0c1bf1f039c3b612b46812b9`. Независимый Git подтвердил единственный archive commit и ожидаемые tree/parent. |
| Потеря ответа push | Повтор с прежним `expectedRemote=absent` вернул `published`. Извлечённый независимо ref совпал с `observedSha` и archive SHA `d1b8d69db9e71d7f0c1bf1f039c3b612b46812b9`. |
| Потеря ответа finish | После перезапуска EDT новый клиент нашёл результат по ветке. Report digest `2900838d28f00ef81e716208d28af3f497f458be86f454200c99adcdd9c44ef1` совпал с отправленным. Handoff digest `2605ebb551256fdb4dae962c713ccb6e40c1bbd0bc7c6dff2c3f6e715940ccc8` совпал с design-stop. |
| Local lock после clear | В четырёх отдельных случаях первый ignore, cache, intent или start получил `foreign`. Совпали байты lock, `.gitignore`, индекса, cache, state и обоих каталогов ledger. |
| CAS кэша | Повтор с тем же operationId вернул прежнюю редакцию и digest. Другой operationId с устаревшей ревизией вернул `revision_conflict` и сохранил данные. |
| Legacy-stop | Возвращены `existing_state` и причина `legacy_migration_required`. Исходный state, индекс и lock сохранены. |
| Отзыв grants | Отдельные перезапуски с отозванными `cacheWrite` и `runBranches` дали отказ и сохранили файлы. Token без ownerKey не восстановил run. Отзыв `coordinate` заблокировал чтение привязанного run даже с исходным ключом. |

Независимый JSONL негативного стенда имеет SHA-256 `94c6e5be63e16c20dd76c6761465fd0eebc4237816161c4e95daf0c2643376c5`. Файл проверки lost-bind имеет SHA-256 `946f866194287d89c4c18084b0f16f79ee9ae424a56ee9c5d86160c8822d6fde`. Журналы содержат fixture IDs и digest без credentials.

На повторном автономном прогоне общий `confirm_project_commit` отклонил archive plan `1cf7ec55-b9a9-4959-9957-6318cb4173df` при действующем archive grant. После рестарта с отозванным archive grant оба confirm отклонены без выдачи commitSha. Native ref и индекс сохранились. Отдельный тест записи ручных evidence при конкурирующей Git branch lock подтвердил отсутствие нового материала и сохранение индекса и чужой блокировки.

## Штатная сборка и независимое ревью

Финальный `mvn verify` на зафиксированном коде завершился `BUILD SUCCESS` в 12:24:38 MSK за 7 мин 16 с. Всего 7539 тестов, 0 failures, 0 errors, 16 skips. Изменённые production и test классы финальной проверки Git ref для ручных evidence пересобраны в этом запуске. Условные сценарии, которым нужен локальный OpenSpec CLI, дополнительно проверены в наборе 15/15. Проверки `openspec validate complete-remote-manual-build-verification --strict` и `git diff --check` прошли.

Независимое финальное ревью выполнил отдельный сабагент **GPT‑6.2 Astra, High**. Он проверил исправления границ полномочий, Git lock, регистронезависимую видимость путей, привязку квитанций архива к типизированной операции, доступность исторических результатов и доказательства после рестартов. Сабагент независимо сопоставил оба архивных коммита, журналы, индексы и bare ref с протоколом. Вердикт — PASS обоих серверных этапов, открытых P1/P2 нет.

Пакет `com.ditrix.edt.mcp.server.repository-3.0.0-SNAPSHOT.zip` содержит 6554887 байт, SHA-256 `d3dac7be78496365cd2463f1658c969d013557aafcebe60f0c2d0bea33723698`.

## Передача харнессу 9.4

Протокол и координаты переданы в текущем чате. Отдельный EDT-стенд доступен на `http://127.0.0.1:18772/mcp`. Использовать авторизацию стенда, полученную у оператора.

| Сценарий | Change и ref | Координата для сверки |
|---|---|---|
| Ручной committee | `app`, `umfo-14815-manual`, `refs/heads/stage2-manual` | Archive SHA `b4dec953b2fbd041de06714064f1faffd6ca0750` |
| Автономный | `app`, `umfo-14815-auto2`, `refs/heads/feature/UMFO-14815-stage2-auto2` | Run `1cc06462-b108-4a6e-b92a-23e91174028c`, опубликованный SHA `0c122c41fa282b3a309e0f53891691e510548ea9` |

Для UMFO-14815 выполнена серверная проверка на синтетических фикстурах. Сквозная приёмка харнесса использует эти координаты для local, действительных ролей OpenCode, BSL/UUID/СКД, человеческого design-gate, Confluence и одного Draft MR через GitLab MCP. Её итог фиксируется отдельно.
