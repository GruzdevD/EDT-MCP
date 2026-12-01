# Приёмка серверного API EDT-MCP

## Контракт потребителя

| Операция харнесса | Инструмент EDT-MCP | Права оператора | Наблюдаемый результат |
|---|---|---|---|
| Explore и research | inspect_openspec, inspect_project_version | contextBranches, read для выбранного change, доступ к исходникам | Страницы файлов с ревизиями, байты контекста, status, instructions и validate. Клиент дочитывает nextCursor. |
| Создание после research | manage_openspec_change, write_change_artifact | create, write; точное имя или changePrefixes; contextBranches | Идемпотентный create по UUID, .openspec.yaml и редакции документов. |
| Design | manage_openspec_change preview/confirm | read, include, contextBranches, commitBranches, commit и согласие | Родитель, дерево, выбранные пути, квитанция и SHA. |
| Блокировка ручного build | coordinate_change | coordinate | Атомарный захват, owner.json v1, checkpoint и повторяемый release по поколению и ревизии. |
| Правка BSL и проверка EDT | read_module_source, write_module_source, capture_project_snapshot | Доступ к EDT-проекту и разрешённым исходникам | Правка по ожидаемому фрагменту с проверкой синтаксиса и снятие снимка рабочей копии. |
| Build | inspect_project_snapshot, preview_project_commit, confirm_project_commit | commitBranches, commit, read/include для документов | Ровно выбранные версии, дерево кандидата и квитанция подтверждения. |
| YAxUnit | run_yaxunit_tests, get_job_status | yaxunit для базы и включённых расширений, настроенная тестовая ИБ | jobId, дерево, состав входов, выполненные тесты и результат. |
| Review и pre-pass | resolve_project_review, inspect_project_version, inspect_change_evidence | read; repositoryInventory для имён, repositoryContent для байтов за пределами проекта, evidence для baseline | Полные страницы Git-дельт с координатами обеих сторон. Клиент применяет BSL pre-pass, UUID и СКД к полученным байтам и проверяет complete. |
| Auto | prepare_harness_worktree, manage_harness_run | ignoreBranches, compareTargets, runBranches, coordinate после привязки | Статус двух правил, наблюдаемые SHA и ahead/behind, состояние прогона, ревизия и байты handoff. |
| Archive | manage_openspec_change, inspect_openspec | archive, read, contextBranches, commitBranches, commit и согласие | Архив, обновлённые базовые specs, SHA одного архивного коммита. |
| Push | publish_verified_commit | publishTargets для конкретных ref и remote | Проверенный commitSha, ожидаемый remote ref и независимо наблюдаемый observedSha. |

## Стендовый прогон от 1 декабря 2026

Отдельный экземпляр Windows EDT, OpenSpec 2.2.0, платформа 1С 8.5.1.1529. HTTP-клиент JSON-RPC работал из временного каталога, без доступа к checkout в своём сценарии. Сервер обслуживал TestConfiguration и TestConfiguration.tests на ветке refs/heads/review-acceptance. Назначение push — локальный bare-репозиторий стенда. Имя change — remote-e2e-5eba8dc3.

| Этап | Независимо проверяемая координата |
|---|---|
| Design | 5193a8b14cc8bc3bf4e2c4357ade290cc25fc5ba |
| Кандидат | Дерево 803f3428446cd3b46b66ac4462b15d2698621ce8, planId 08c00b93-66ca-45a9-a107-695e8d9b2112 |
| YAxUnit | Job 2b63c30e-d0aa-4d37-a8b3-faaed26e543a. tests_SampleTests.CallsBaseConfigCalcModule, один PASSED, пропусков 0. |
| Build и review | fdc20830e63e8569090fc50e6bdf17cd8ec9116b, complete=true, одна build-дельта от design SHA. |
| Archive и push | 38589f86501aa6c345bfacb83ceef2135ca6ccc2; при сверке обоих ref ahead=0, behind=0. |

После новой HTTP-сессии повтор создания вернул исходную квитанцию. Повторное подтверждение design и archive вернуло исходные SHA. Повтор публикации вернул published. На сервере git diff --cached показал только добавление foreign.txt. Два правила .gitignore добавлены с проверкой Git. До push операция compare сообщила remote_branch_absent.

## Проверка прав и восстановления

Для второго change accept-prefix-e2e оператор задал только префикс accept- и разрешённые действия. Клиент оборвал HTTP-ответ create после заголовков. Повтор с исходным UUID вернул created, после чего клиент записал proposal, подтвердил design и подготовил archive. EDT был перезапущен между preview и confirm. Новый клиент подтвердил сохранённый план ddedcbcc-1b93-4567-a3f8-a7745a4280dd и повторно получил тот же SHA 75d26d97b95e638c96edbec8e3934d34c5848492. Содержимое архивного proposal совпало побайтно. Для первого change строгая валидация через MCP прошла отдельно для архивных документов и базовой spec. После рестарта повтор публикации первого плана подтвердил исходный remote SHA.

Инвентаризация репозитория за build-дельту вернула complete=true и единственный путь tests/TestConfiguration/src/CommonModules/Calc/Module.bsl с обоими Git blob ID. Профильный JUnit-набор прошёл 59 проверок, включая сравнение BSL pre-pass, UUID и СКД с закреплённым харнессом a1f5d759. Шесть HTTP-проверок отказа для чужого repoId и проверка каталога tools/list прошли на стенде.

На момент проверки у ветки feature/UMFO-14815 репозитория opencode-1c-harness было 613 достижимых коммитов. Переход через границу 4096 воспроизведён в отдельном JGit-репозитории.

Maven/Tycho собрал p2-репозиторий. Файл mcp/repositories/com.ditrix.edt.mcp.server.repository/target/com.ditrix.edt.mcp.server.repository-3.0.0-SNAPSHOT.zip имеет SHA-256 b22da1092dbf83f1f341fc5a8622259f9c5423ccfaf2acf1cf1a5e2f5d0af347. Стендовый экземпляр EDT загружал собранные из тех же исходников классы в собственном тестовом bundle. Внешний remote и рабочие проекты потребителя в прогоне не участвовали.

## Повторная приёмка после независимого ревью

Исправлены девять замечаний первого прохода. Независимый ревьюер дополнительно проверил сценарии незавершённой записи Git, смены HEAD, staged-only evidence и сохранения постороннего индекса. В последнем проходе он подтвердил закрытие оставшихся двух замечаний по коду. Исполняемые проверки проведены отдельно.

- Профильный JUnit-набор выполнил 61 тест. В тесте аварии дочерняя JVM завершилась через Runtime.halt(79) после PREPARED во время открытой NTFS-транзакции. Родитель проверил исходный HEAD, отсутствие четырёх lock-файлов, сохранение чужого staged-файла и повторную публикацию точного SHA из журнала.
- Проверены отзыв grant непосредственно перед push, чтение байтов кандидата, права одного имени на разных ветках, рабочая квота preview, тикет-префиксы, перенос staged-only evidence, ротация двух снимков EDT, конфликт локальной правки и смена run.
- HTTP-клиент записал designVisual и exploreSummary, прочитал будущую базовую spec до confirm и после открытия новой сессии повторно получил тот же archive SHA e4790eb639201e467d167761d075e1b9945ca5b9. Git независимо подтвердил blobId 0f559ffb00542a86ae768b3ff9e7062be8c1b0f1. В индексе остался только foreign.txt. Через HTTP также пройдены два последовательных start/finish и повторное завершение каждого run.
- Прошли шесть HTTP-проверок отказа, сверка каталога tools/list и строгая проверка OpenSpec. Maven/Tycho собрал p2 ZIP с SHA-256 3aac00b3e72dacfee60dc18f125040c6e93a5019513b3d238c3630202512b638. Прогон YAxUnit описан в первоначальной приёмке.
