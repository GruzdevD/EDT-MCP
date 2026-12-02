# Серверная приёмка этапа 1

Прогон выполнен 1 декабря 2026 года на отдельном Windows EDT. HTTP-клиент запускался из каталога без checkout, а инструмента `git` не было в `tools/list`. Сервер работал с синтетическим change `remote-e2e-5eba8dc3` в репозитории `app` на `refs/heads/stage5-acceptance`. Исходный design взят из ранее принятой фикстуры. Независимый fixture-reviewer запросил `REVISE` после чтения первого коммита через MCP.

## Критерии 5.1–5.6

| Критерий | Наблюдение |
|---|---|
| 5.1 | В отдельном worktree `stage5-metadata` клиент без checkout сверил утверждённый design с Git, сохранил красный baseline до правки рабочего кода, изменил метаданные `CommonModule.Calc` через EDT и проверил BSL. После staging проверены три файла. Append ревью шагов 5–6 сделал зелёный предварительный план устаревшим. После повторного preview зелёный результат сверили с окончательным plan и подтвердили именно его. |
| 5.2 | Два окончательных кандидата прошли один и тот же тест YAxUnit с нулём skips. После каждого зелёного прогона подтверждён именно его план. Независимый Git подтвердил два build-коммита, родителя и дерево каждого, обе дельты и `BASE..final`. |
| 5.3 | После истечения snapshot и рестарта восстановлен первый baseline. Проверены изменения production и документов, неизменность тестовой группы после baseline, два маркера и два BSL-файла вне diff. На диске получен FAILED, у final SHA получен PASSED при совпадении tree, manifest, порядка проектов, настроек среды, selectors и executed tests со вторым кандидатом. |
| 5.4 | Все десять случаев проверены на отдельном EDT. Случай с ignored-untracked helper выполнен в отдельном синтетическом worktree той же установки. |
| 5.5 | Паспорт стенда дополнен измерением NTFS 3.1. Дескрипторы каталогов EDT и трёх worktree вернули сектор 512 байт и кластер 4096 байт. |
| 5.6 | Семь воспроизведённых сбоев исправлены. Штатный `mvn clean verify` собрал p2 и завершился с 7512 тестами, 0 failures, 0 errors и 14 skips. Строгая валидация OpenSpec прошла. Legacy preview и confirm повторно прошли без новых repository-grants. Протокол и координаты для отдельной приёмки `/1c-dev-build` переданы владельцу в текущем чате по его указанию. |

Итог этапа 1 — **PASS**, 2 декабря 2026 года.

## Отдельная metadata-фикстура для 5.1

Дополнительный прогон 1–2 декабря выполнен на той же отдельной установке Windows EDT. Использовались собственный worktree `metadata-repo`, workspace `metadata-workspace` и HTTP-клиент из каталога без checkout. `tools/list` не содержал `git`. Утверждение design относится к синтетической фикстуре. Клиент сверил verdict `APPROVE`, Git blob и байты документа в разрешённом ref.

| Измерение или координата | Значение |
|---|---|
| Маршрут | `app`, `refs/heads/stage5-metadata`, `stage5-metadata` |
| Утверждённый design | Commit `7902488615c56943997f059e097c4ed6827da310`, Git blob `ae2acfe2d4f713521bf1385cd4b272575f7505d5` |
| Ревизия design-review | `8ebab944815e2dc6af7fcd7d7ac4fd84747a77af287a8e572570e00fefe5a967` |
| Первый красный baseline | Цикл `metadata-red`, job `70f9757e-e23b-4bad-afda-ce0fae55139c`, 60,538 с, отчёт SHA-256 `3409dd7b544db84dc55ababfeb27cd33117c3f7e0b1496d9c8e8398b962445f2` |
| Предварительный зелёный кандидат | Plan `0410344d-270a-4a2e-9a27-9414fe5ac7b0`, job `598c1f52-61d0-4365-85a0-27cc5eae940d`, 63,029 с |
| Ревизия журнала после ревью | `e7c4c897e987b8dbb68519d1e4f27d0fcbdd1b3b0fe4b8b44dd50541d975de7b` |
| Снимок окончательного плана | `0c60a9ee-35f1-4307-9563-a7f73aff9070`, capture 399 мс, 3 выбранных entryIds |
| Окончательный planId и candidateInputsId | `944536de-dab8-406f-87b0-ed887203770e` |
| Окончательная job | `0f148f6c-66c3-420d-bde9-8eb8543a1476`, PASSED, 108,311 с, 1 test, 0 skips |
| Дерево и подтверждение | Tree `7089f7fb54511b29f7353ae48a10fe02bab6c29e`, commit `a70e3c312fcc5466d9162cf416900e9a44bd8f31`, confirm 639 мс |
| Git bundle фикстуры | `stage5-metadata-fixture.bundle`, SHA-256 `57406dfe5aa937522b7d1f73aa16082a7a4d93da8134227b77f07eb20fa90033` |

Первый прогон `tests_SampleTests.CallsBaseConfigCalcModule` получил 6 при ожидаемом значении 7. Результат `FAILED` с удержанным отчётом прочитан до вызова `modify_metadata` и правки рабочего `Calc.Add`. Через `get_metadata_details` подтверждён комментарий `Metadata acceptance 5.1`. Для рабочего модуля `write_module_source` вернул `syntaxCheck: passed`. Полная инвентаризация после staging показала `Calc.mdo`, рабочий `Module.bsl` и тестовый `Module.bsl`. Байты каждой disk-стороны сверены с закреплённым digest и blob в индексе.

После итогового append сервер отклонил confirm предварительного зелёного плана с причиной изменения Git-состояния. После прерывания HTTP-соединения клиент получил свежий snapshot и окончательный preview по той же ревизии журнала. У нового кандидата проверены selector, выполненный тест `tests_SampleTests.CallsBaseConfigCalcModule.CallsBaseConfigCalcModule`, отсутствие skips и соответствие job дереву плана. Независимый Git подтвердил parent, tree и запись `Calc.mdo` с новым комментарием в коммите. Blob метаданных сменился с `c85e4a7d7a8034f78dd8ad41782210f6f33ec877` на `bf54ea44ea4926dca9642793a3ede9a4435b634b`. Новый файл содержит 351 байт, SHA-256 `69d1ff61b4106157e909a1ad30ee861b08e9a81f43daa6682ae30daa11ecc242`.

## Координаты двух build-коммитов

| Поле | Первый цикл | Второй цикл после REVISE |
|---|---|---|
| planId | `a1281054-a220-4326-943a-6afffc8a1335` | `01f157d7-ee10-4d21-ba01-9077e73f124e` |
| candidateInputsId | `a1281054-a220-4326-943a-6afffc8a1335` | `01f157d7-ee10-4d21-ba01-9077e73f124e` |
| jobId | `bd8eada6-a475-4cfb-b367-b10ff2f46230` | `4425eabd-68a2-4b9f-a42a-9018d92f4b0e` |
| Ревизия журнала | `9c23f7c746441d8596980f0401c1228c79c38c7e9808feea67b70abddfd80483` | `434929bba071fd7af671b9289d20dc66ac51255b59cd7def7d7df33fab987ad1` |
| parentSha | `5193a8b14cc8bc3bf4e2c4357ade290cc25fc5ba` | `8e64326b6e8fcc026def5f8cb2e15a9ff40ca512` |
| treeId | `394f56f8891013432eca7fbeb43950b92630f4ca` | `83f153828e8519fbd2949e500c459276b295bdd6` |
| commitSha | `8e64326b6e8fcc026def5f8cb2e15a9ff40ca512` | `e7286a5dc3d84dfd3d716f784655214232759f08` |
| confirm, мс | 491 | 439, включая чтение квитанции после отброшенного ответа |

Первая дельта добавила `iteration-log.md` и изменила `tasks.md`, `tests/TestConfiguration/src/CommonModules/Calc/Module.bsl` и `tests/tests/src/CommonModules/tests_SampleTests/Module.bsl`. Вторая добавила `dev-build-review.md` и изменила журнал и модуль Calc. `BASE..final` содержит эти пять путей. В индексе остался посторонний staged `foreign-stage5.txt` с blob `80d078f531e5b195dae72985b9a46563d45bd6f5`.

## Восстановление и независимый запуск

Первый красный baseline хранится в цикле `step5-red-before-fix` под jobId `c8521dcd-3b11-4384-a6de-d366467e4fc5`. До и после рестарта получены `FAILED`, `baseline=true` и SHA-256 отчёта `7317a59b9b116a7fc9739e14a40c343ea32381cbd8c8af37501919d6b38fd8ac`.

| Группа и путь относительно проекта или change | SHA-256 baseline | SHA-256 final |
|---|---|---|
| production `src/CommonModules/Calc/Module.bsl` | `2556a253525aec35845fc94673c4cbdcc2f5cca496173927c1eef89a0ab25f30` | `25c4fbdebf33a6682be0fd984a26bb55996a87cbaca250b739a0e5f92e7a692d` |
| tests `src/CommonModules/tests_SampleTests/Module.bsl` | `5ccea2a50e60a2aee342a363acd52eff06a08b3f281e5881ca7fae02a793d9ee` | тот же SHA-256, дельта tests пуста |
| documents `tasks.md` | `f774846ab746b082c98e260b45170aa48762b29d58c3f8cb9db6a47217a8d814` | `fe081aab8d547ae7282d4aae0b8c443100fccf97a8dd22d956f5e8a7e288aeb9` |

Обе стороны присутствуют. Production и документы сверены с байтами `git cat-file` на BASE и final. Тест подготовлен до красного baseline и после него сохраняет ту же редакцию. Содержимое вне diff сверено по BASE и final для caller `tests/tests/src/CommonModules/Calc/Module.bsl` и теста `tests/tests/src/CommonModules/tests_FailureDemo/Module.bsl`.

Первая дельта добавила `STEP5_SURVIVING` и `STEP5_REMOVED_ON_REVISE`. Вторая сняла только `STEP5_REMOVED_ON_REVISE`. В адресном чтении final остался первый маркер.

| Источник | Job | Результат |
|---|---|---|
| Рабочее дерево после изменения Calc | `3408b763-98a3-46d2-8ae1-a962a2f56a0e` | FAILED, 0 skips |
| Независимый запуск по final SHA | `62055177-6e6e-4c2f-a2ad-1cc3a0564a15` | PASSED, 0 skips |

Запуск по final и второй окончательный кандидат использовали `TestConfiguration` и затем `TestConfiguration.tests`, дерево `83f153828e8519fbd2949e500c459276b295bdd6` и manifestId `2414379563c90dfa6729d85bbfb0ce94718f7b1bca9388a93ec76f6168003e06`. Селектор `tests_SampleTests.CallsBaseConfigCalcModule` фактически выполнил один тест `tests_SampleTests.CallsBaseConfigCalcModule.CallsBaseConfigCalcModule`.

## Сценарии 5.4

| Сценарий | Ожидаемый исход и наблюдение |
|---|---|
| Суженный scope | Snapshot `9f881556-dafb-41fe-ada8-be1bf3c1a55c` вернул полную страницу из 17 путей EDT-проекта. Preview отказал с причиной о необходимости полного repository-гейта. |
| Новый staged CI вне проекта | Snapshot `cefcfc07-3a8d-4240-bb86-2786dfbb1a93` показал `fixture-ci/new.yml`, staged add с отсутствующей HEAD-стороной. Адресное чтение вернуло 17 байт с SHA-256 `a45c41d22565fd1800f36811517d566f0ca4dc8e393b4369b745cf7a5598aea7`. Эта контрольная правка не дошла до коммита. |
| Удалена tracked-настройка | Snapshot `28518369-f845-4ad4-8d4e-d92bca4dae7e` показал удаление `tests/tests/.settings/com.e1c.v8codestyle.bsl.prefs`. Прежние байты сверены с файлом, сторона disk отсутствовала. После восстановления файла план `f823db2e-d625-4b6c-b6d8-f96fa1adf799` получил stale. |
| Посторонний staged с момента гейта | Оба selective commit прошли с сохранением исходного blob `foreign-stage5.txt` в индексе. |
| План устарел | Посторонний staged CI, отдельное изменение правила ignore и отдельное восстановление tracked-настройки дали stale. Для каждой операции SHA рабочего ref и SHA-256 индекса сохранились побайтно. |
| Потерян ответ confirm | Клиент отбросил тело второго confirm. После TTL и рестарта повтор того же planId вернул исходные SHA, parent и tree. `BASE..final` по-прежнему содержал два коммита. |
| Рестарт после TTL | Прочитан исходный FAILED baseline с совпавшим digest. Запрос к исходному snapshot перед рестартом получил отказ по истечению. |
| Усечённый patch, обе версии доступны | Snapshot `4d6cd9bc-c3f6-4840-be58-96e282062141` вернул `inputLimit`. Из одной страницы HEAD и 12 страниц disk собраны 3330 и 182000 байт. Размеры, байты и SHA-256 совпали с эталоном, `git diff --no-index` восстановил дельту. |
| Усечённый patch, сторона недоступна | При отказе чтения обязательной disk-стороны того же snapshot после рестарта клиент остановился до confirm. Windows-тесты отдельно подтвердили отказ выдачи байтов и patch без `repositoryContent`. |
| Ignored-untracked helper | Git подтвердил, что 487 байт `tests/tests/src/CommonModules/tests_MathHelper/Module.bsl` есть только на диске и покрыты ignore. Repository-инвентаризация и манифест кандидата исключили путь. `tests_SampleTests.MathHelperSubtracts` дал PASSED на snapshot `0b3c027c-2450-494a-a079-6532fa28e2aa` в job `ca992d59-b065-4dd9-884d-3156f4771f2e` и FAILED по candidateInputsId `a4dc6f69-1fd7-41de-8a64-70056bedbd28` в job `68ce2e41-5008-43e5-8e5d-efe4dcb7f95d`. Красный baseline удержан для `ignored-helper-red`, confirm не выполнялся. |

## Паспорт стенда

| Параметр | Значение |
|---|---|
| ОС и файловая система | Windows 11 Pro, 10.0.26200, NTFS 3.1, сектор 512 байт, кластер 4096 байт |
| Git | `2.56.1.windows.1` |
| EDT | `2026.2.2.21` |
| Платформа 1С | `8.5.1.1529` |
| OpenSpec | `2.2.0` |
| Grants основного прогона | `repositoryInventory`, `repositoryContent`, `stageBranches`, `commitBranches`, `commit`, `yaxunit`, для change `read`, `include`, `write`, `report`, `append`, `evidence`, `coordinate` |
| Дерево final | 77 blobs, 83 049 байт, максимальный blob 23 835 байт |
| Entry IDs | 2 выбранных исходника в первом цикле, 1 во втором |
| Снимок staged CI | 503 мс, 1 изменённый путь, 17 байт |
| Manual evidence | raw 46 байт, probe 48, checkpoint 53, два сохранённых диагностических снимка по 58 байт |
| Глубина final | 8 достижимых коммитов в ветке стенда |
| Отдельная история | Цель №4097 прочитана после порции в 4096 посещений. №8193 получила `history_limit` при 8192 посещениях. При смене ref продолжение отклонено. |
| Job с отдельной pinned dependency | 59,523 с, 1 выполненный тест, 0 skips |

Рабочий snapshot хранится 10 минут, максимум 4 снимка на клиента, 16 на сервер и 192 MiB в общем реестре. Достигнутый лимит удержания требует ожидания истечения. Preview действует до 5 минут и до истечения снимка. Рабочий обход ограничен 50 000 именами, глубиной 96, 30 секундами, 4 MiB на файл и 64 MiB на захват. Превышение блокирует полный гейт. Адресное чтение продолжает по 16 KiB, инвентаризация по 20 строк. Бюджет patch составляет 128 KiB входа, 4000 строк и 16 KiB вывода. При усечении обе адресные стороны требуются для продолжения.

Материалы ручного build и квитанции build удерживаются семь суток. Предел ручного evidence составляет 256 KiB на файл, 128 материалов и 16 MiB на change. При отзыве права или истечении следует остановить чтение. Эти измерения относятся к фикстуре. Объём, глубина истории и параметры UMFO-14815 в этом прогоне не измерялись.

Версия тома измерена через `DeviceIoControl(FSCTL_GET_NTFS_VOLUME_DATA)` на дескрипторах каталогов `edt`, `stage5-repo`, `metadata-repo` и `helper-repo` с правом чтения атрибутов. Во всех четырёх случаях получено по 128 байт, `NTFS_EXTENDED_VOLUME_DATA` содержит major 3 и minor 1. Запрос к каталогу выполнился с правами пользователя стенда. [Описание запроса от Microsoft](https://learn.microsoft.com/en-us/openspecs/windows_protocols/ms-fscc/fbe90f35-4d11-4b19-b53c-8f625636eaff)

Без `repositoryInventory` и `repositoryContent` прежний клиент подтвердил legacy-коммит `5ebdd41b94b6c65ac92b8d15f92d41e0d9a76880` на `refs/heads/stage5-legacy`. Повтор Step 5 confirm с отозванными grants получил отказ. При повторном старте сервера raw, probe и checkpoint вернули все исходные байты. Запись 262145 байт отклонена по лимиту файла.

После отброшенного HTTP-ответа на append `7c295aa5-c9cd-47f9-80f5-930c4120edec`, следующей записи и рестарта повтор вернул исходную редакцию `17e1cc518e9a161b8305358bfa1e1bcbabaac72dafee0d3c526c4b34222bf144`. Содержимое журнала сохранило более позднюю редакцию. Изменённое тело и устаревший CAS отклонены.

При отозванных `read` и `report` операции чтения raw и записи другого материала вернули отказ. Байты индекса сохранились. Windows-тест отдельно подтвердил отказы при наличии материала в индексе или HEAD и при устаревшей редакции coordinate. В live-прогоне ручной checkpoint сохранён при действующем владельце и прочитан новым клиентом после рестарта без запуска auto-state.

## История и отдельная зависимость

В baseline compare группы production, tests и documents прошли проверку для цели №4097. Запрос по цели №8193 достиг `history_limit` отдельно в каждой группе. Для commitSource лимит проверен по отдельности на базе и на расширении из другого репозитория. При лимите или отзыве права выполнения расширения ответ не содержал jobId.

Job `9c52f3a4-a1e8-475a-87e4-b8357c9e79d6` выполнил `tests_SampleTests.CallsBaseConfigCalcModule.CallsBaseConfigCalcModule` с результатом PASSED. Сначала использована база `f1ed91b9f20ed6c0d04cafec1a62c123fe175a50` из `app`, затем расширение `da2aca317d4516222870999ff8cca47145f4df7f` из `dependency`. Независимое вычисление из байтов Git подтвердило оба дерева, fingerprints и manifestId `57dafda90c6ebf0eebc8672841f31c61ee1b45ab138643a8729e7d72b8cc3db4`.

## Данные для харнесса

Для повторения прогона нужны `repoId=app`, `refs/heads/stage5-acceptance`, `remote-e2e-5eba8dc3`, база `5193a8b14cc8bc3bf4e2c4357ade290cc25fc5ba`, final `e7286a5dc3d84dfd3d716f784655214232759f08` и цикл `step5-red-before-fix`. Стенд EDT слушает `http://127.0.0.1:18771/mcp`. Утверждённый metadata-сценарий и его координаты приведены выше. Пакет и протокол переданы владельцу в этом чате для отдельной приёмки настоящего `/1c-dev-build`.

## Разбор семи сбоев штатной сборки

| Сбой | Причина и исправление |
|---|---|
| `BuiltInToolTestCoverageTest.everyRegisteredToolHasATestOrIsAllowlisted` | Для `ManageOpenSpecChangeTool`, `CoordinateChangeTool`, `PrepareHarnessWorktreeTool`, `PublishVerifiedCommitTool`, `ManageHarnessRunTool` и `InspectOpenSpecTool` добавлены отдельные тесты обязательных параметров. |
| `SchemaExecuteParamParityTest.everyDeclaredPropertyIsReadInExecute` | Анализатор не распознавал локальные обёртки `arg` и аргумент карты `p`. Обработчики используют прямые вызовы `JsonUtils` с точными wire-именами. Проверка схем осталась обязательной. |
| `ChangeTransitionTest.newJvmRecoversCheckpointAfterWriterExitsBeforeAcknowledgement` | В Tycho системный classpath указывал на Equinox launcher. Дочерняя JVM получает пути host и fragment bundle, выходные каталоги fragment из `osgi.dev` и фактические библиотеки Gson, JNA и JGit. |
| `GitBuildInputsTest.externalDependencyUsesPinnedGitTreeEvenWhenWorkingTreeAdvances` | Фикстура унаследовала `filter.lfs` из системного Git-конфига машины. Процесс тестов Tycho использует `GIT_CONFIG_NOSYSTEM=1` и собственные настройки фикстур. |
| `GitBuildInputsTest.readsPinnedDescriptorAndForeignSourceFromGitAndAppliesOnlySelectedDiskBytes` | Та же зависимость от системного Git-конфига. Проверки фильтров и нормализации в сервере сохранены. |
| `ProjectCommitExecutionTest.stageRechecksSystemAttributesAndAcceptsDiffDrivers` | Унаследованный фильтр вызывал stale раньше проверки атрибутов. Изоляция тестового конфига оставляет доступным явно заданный fixture-файл `gitattributes`. |
| `ProjectCommitExecutionTest.stagesNewBslAndMetadataAgainstThePinnedDiskWhilePreservingForeignIndex` | Унаследованный фильтр вызывал stale при staging. Изоляция позволяет проверить запись выбранных BSL и metadata и сохранение чужого blob в индексе. |

После повторного развёртывания прежний клиент без `repositoryInventory` и `repositoryContent` получил обычный preview и подтвердил commit `d90026c25c29933c6df3054a106f481b42ec957b` на `refs/heads/stage5-legacy`. Plan `1a5afe8f-757e-47d5-b5e4-83b8373db280`, tree `eb5422be16c998e9a094f77d6e6c0050b5021528`. Явный запрос repository scope получил отказ. Основной ref сохранил `e7286a5dc3d84dfd3d716f784655214232759f08`.

Штатная сборка Maven/Tycho выполнена из `mcp/pom.xml` командой `mvn -o --batch-mode -T 1C clean verify` на локальном кэше зависимостей. Результат `BUILD SUCCESS` получен в 09:52:37 MSK за 7 мин 38 с. Итоговый `com.ditrix.edt.mcp.server.repository-3.0.0-SNAPSHOT.zip` содержит 6464480 байт, SHA-256 `f4c944b66c9d1826a05a7f8364878d6941b6530f678ce678519ad50313b64c6f`. Строгая валидация пройдена для основного изменения и `stage5-metadata`.
