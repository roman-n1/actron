# Actron

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [日本語](README.ja.md)

![Actron](doc/assets/actron-chaos-to-order.png)

[![Maven Central version](https://img.shields.io/maven-central/v/io.github.roman-n1/actron-statechart)](https://central.sonatype.com/artifact/io.github.roman-n1/actron-statechart)

**用 Kotlin 的型別系統描述狀態機，為 Kotlin Multiplatform 應用程式實作 MVI。**

寫城市搜尋時，使用者已經輸入了 Novosibirsk，Moscow 的結果才回來。該取消哪次請求？舊結果還能改畫面嗎？在 Actron 裡，這些規則跟狀態寫在一起。同一份定義可以直接執行、產生狀態圖、做測試，還能用來回放問題現場。

畫面透過 `dispatch` 送出 Action，讀取 `snapshot.context`。狀態機決定下一步，Store 按接收順序處理 Action，提交狀態後再執行可暫停的操作。導覽、Repository 和相依性注入由 App 負責。

[本來只想改一下 Kotlin 的 MVI Reducer，怎麼連時光機都做出來了？](https://ithelp.ithome.com.tw/articles/10425930) 這篇 iT 邦幫忙的文章以 Weather 的城市搜尋為例，示範如何略過過期的搜尋結果，以及如何在不重新發送請求的情況下回放畫面狀態。

## 面向 AI 程式開發代理的 MCP Inspector

**檢查狀態機行為，找出第一個差異，並從記錄中重現錯誤。**
開發者 MCP 伺服器將 Inspector 和型別化重播接入結構化、唯讀的工具：

- 觀察受支援且經擁有者明確授權的即時開發工作階段，檢查已提交的狀態、轉換和觀測缺漏。透過獨立的因果決策記錄追蹤命令、計時器和過期結果。
- 匯入測試人員選定的型別化記錄，針對明確註冊的狀態機定義和版本逐步驗證。即使去識別化顯示相同，也能識別 context 或 effect 的差異類型。
- 可信的應用程式測試夾具提供明確的正確性判準時，可取得可執行的迴歸測試；產生的原始碼僅可用於經核准的合成測試夾具，發現差異本身不代表哪種行為正確。

從原始碼檢出後執行 `./gradlew :weather:debugTools:runOfflineWeatherInspector`，選擇 **Start QA typed recording**，用合成資料執行搜尋，預覽所選記錄並確認儲存到本機。[開發者重播指南](verification/developer-replay/README.md) 說明如何指定該檔案和註冊應用程式自己的狀態機；也可參閱 [MCP 伺服器設定和工具](tooling/actron-mcp/README.md)。

這是僅限原始碼檢出、明確選擇啟用的開發工具，不是已發佈的執行階段相依套件。去識別化的唯讀歷史不能直接執行重播，原始型別化記錄應當作應用程式資料保護。不提供遠端操作或自動傳送能力。

## 安裝

在 Gradle 的 `repositories` 區塊中加入 `mavenCentral()`，在 [Maven Central](https://central.sonatype.com/artifact/io.github.roman-n1/actron-bom) 選擇已發佈的 BOM 版本。BOM 只統一版本，不會自動引入任何模組，也不會設定 Kotlin、Gradle 或 AGP 版本。發佈標籤中的版本目錄和 Gradle Wrapper 是經過驗證的組態，並非最低需求。使用不同工具鏈時，請執行[宿主工具鏈驗證](verification/published-consumer/README.md#host-toolchain-profile)，再建置並測試實際的發佈應用程式。

```kotlin
// Kotlin Multiplatform build.gradle.kts in your application
val actronVersion = "VERSION_FROM_MAVEN_CENTRAL"

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(project.dependencies.platform("io.github.roman-n1:actron-bom:$actronVersion"))
            implementation("io.github.roman-n1:actron-statechart")
            // Optional: implementation("io.github.roman-n1:actron-decompose")
        }
    }
}
```

只開發 Android 時，把相依套件寫在 App 模組的 `dependencies` 中。本文範例對應目前的原始碼。在 App 的 `settings.gradle.kts` 中加入 `includeBuild("../actron")` 即可使用相鄰目錄裡的原始碼。各模組的目標平台和 CI 覆蓋範圍見[平台支援表](doc/guides/platform-support.md)。

Android 發佈版只在 `implementation` 中加入需要的執行階段模組；Inspector 僅在 Android App 模組（`:app` 或 `:androidApp`）中使用 `debugImplementation`，整合程式碼放在 `src/debug`，`actron-test` 僅放在測試來源集中。不要把除錯工具放入 `commonMain`、共享 KMP 程式庫的 `androidMain` 或發佈版。請參閱[完整的 BOM / release / debug 設定](README.md#installation)與[實體隔離檢查](doc/guides/release-boundary.md)。

## 從計數器開始

計數器只有一種狀態，變的是數字。`on` 宣告能處理的 Action，`target` 回傳完整的新狀態。

```kotlin
import actron.core.Action
import actron.statechart.machine.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

data class CounterState(val count: Int = 0)
sealed interface CounterAction : Action {
    data object Increment : CounterAction
    data object Decrement : CounterAction
}

val counterMachine = screenMachine<CounterState, CounterAction, Nothing>(
    id = DefinitionId("counter"),
    version = DefinitionVersion("1"),
    initial = CounterState(),
) {
    state<CounterState> {
        on<CounterAction.Increment> {
            target { state.copy(count = state.count + 1) }
        }
        on<CounterAction.Decrement> {
            target { state.copy(count = (state.count - 1).coerceAtLeast(0)) }
        }
    }
}

fun counterStore(scope: CoroutineScope) = MachineStore(
    machine = counterMachine,
    context = CounterState(),
    scope = scope,
    coroutineContext = Dispatchers.Default,
)
```

在所有者的生命週期內只建立一次 Store。`store.dispatch(CounterAction.Increment)` 將操作加入佇列，若設定為延遲啟動，這時才會啟動 Store。呼叫結束時，狀態可能還沒更新。訂閱 `store.state` 讀取快照，銷毀時關閉 Store。`Nothing` 表示沒有一次性事件。

在 Compose 中匯入 `actron.compose.collectAsUiState` 和 `androidx.compose.runtime.getValue`，用 `val snapshot by store.state.collectAsUiState()` 在主執行緒收集狀態。平台需要提供 `Dispatchers.Main`。每台狀態機按順序處理輸入，使用執行緒池時執行執行緒可能變化。詳見[執行緒與生命週期](doc/guides/machine-mvi.md)。

## 等使用者暫停輸入再搜尋，並取消前一次請求

[Weather 的城市搜尋](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt)把計時器交給狀態機。使用者停止輸入 350 毫秒後才開始搜尋。

```kotlin
state<CitySearchState.Debouncing>(id = StateId("Debouncing")) {
    on<CitySearchAction.ChangeQuery> {
        target { action -> CitySearchState.QueryChanged(query = action.query, revision = state.revision + 1) }
    }
    after(350.milliseconds) {
        target { CitySearchState.Loading(query = state.query, revision = state.revision) }
    }
}
```

如果使用者繼續輸入，離開 `Debouncing` 就會取消計時器。如果計時器先到期，Store 先提交 `Loading`，然後執行它的 `onEnter`。

```kotlin
onEnter {
    val result = requestAction<CitySearchAction>(
        onFailure = { CitySearchAction.Failed(state.revision, "Could not load cities. Try again.") },
    ) {
        CitySearchAction.Found(state.revision, repository.search(state.query.trim()))
    }
    dispatch(result)
}
```

[requestAction](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/core/mvi/RequestAction.kt) 保留協程的取消機制，把請求失敗轉換成 Action。離開 `Loading` 會取消請求，Store 也會忽略失效的進入狀態時啟動的工作回傳的結果。恢復時，未完成的進入狀態時啟動的工作從儲存的狀態重新開始。

還有一種情況：舊結果已經到了目前的處理器。用 `revision` 核對它屬於哪次搜尋。

```kotlin
state<CitySearchState.Loading>(id = StateId("Loading")) {
    on<CitySearchAction.Found> {
        guard("search-found-revision", "Results belong to an older search") { action ->
            action.revision == state.revision
        }
        target { action -> CitySearchState.Success(state.query, state.revision, results = action.results) }
    }
}
```

`guard` 和 `target` 同步執行。來源狀態的具體型別在規則中可用，存取 `query` 無需轉型。`target` 的回傳型別決定圖上的目標節點。明確指定的 ID 可以在類別重新命名後保持節點識別碼穩定。

```kotlin
import actron.core.Action
import actron.statechart.StateId
import actron.statechart.machine.DefinitionId
import actron.statechart.machine.DefinitionVersion
import actron.statechart.machine.screenMachine

sealed interface SearchState {
    data class Loading(val query: String) : SearchState
    data class Ready(val items: List<String>) : SearchState
}

data class Found(val query: String, val items: List<String>) : Action

fun searchMachine(query: String, search: suspend (String) -> List<String>) =
    screenMachine<SearchState, Found, Nothing>(
        id = DefinitionId("search"),
        version = DefinitionVersion("1"),
        initial = SearchState.Loading(query),
    ) {
        state<SearchState.Loading>(id = StateId("search-loading")) {
            onEnter {
                dispatch(Found(state.query, search(state.query)))
            }
            on<Found> {
                guard("query-matches") { action -> action.query == state.query }
                target { action -> SearchState.Ready(action.items) }
            }
        }
        state<SearchState.Ready>(id = StateId("search-ready"))
    }
```

只發一次的事件用 `store.event`。如果畫面重建後仍要處理某個效果，可以啟用保留機制，處理完成後[確認已處理](actron-compose/pending-effects.md#collect-and-acknowledge)。已有 App 可以從[整合指南](doc/guides/integrating-actron.md)開始。

## 元件重建時怎麼辦？

```kotlin
import actron.decompose.retainedMachine

// Using counterMachine from the quick start:
val store = componentContext.retainedMachine(
    key = "counter",
    machine = counterMachine,
    initial = CounterState(),
    coroutineContext = Dispatchers.Default,
)
```

使用 [Decompose](actron-decompose/README.md) 時，InstanceKeeper 負責管理 Store 和執行 `onEnter` 的 CoroutineScope。元件重建後會沿用兩者，直到 InstanceKeeper 被銷毀。請避免在 `onEnter` 中保留舊元件或其生命週期範圍的參照。

## 一個畫面需要幾台狀態機？

- 查詢內容、計數等資料用欄位表示。允許的操作或任務生命週期發生變化時，再拆成不同狀態。
- 登出時要一起離開聊天和連線狀態，可以用[層級與歷史](actron-statechart/README.md#typed-hierarchy-history-and-completion)。
- 連線狀態和上傳進度各自變化，但要共享同一份快照，可以用[平行區域](actron-statechart/README.md#typed-parallel-regions)。
- [天氣畫面](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/app/assembly/WeatherMachines.kt)用 `MachineGroup` 連接頁面和三張卡片。路由把更新事件轉換成各自的 Action。每台狀態機有自己的佇列，多台狀態機的更新無法保證同時生效。需要父子流程在同一份快照中原子更新時，使用[子狀態機](actron-statechart/README.md#state-local-typed-invocation)。

## 先決定，再執行 I/O

`Machine.decide` 接收快照和輸入，回傳包含命令、計時器變化和效果的決策。下面的測試不需要啟動 Store 或協程。

```kotlin
val started = counterMachine.decide(
    counterMachine.initialSnapshot(CounterState()), MachineInput.Start(MachineTime.Zero),
)
val incremented = counterMachine.decide(
    started.snapshot, MachineInput.Dispatch(CounterAction.Increment, MachineTime.Zero),
)
// incremented.snapshot.context.count == 1; no Store or I/O was started.
```

`MachineStore` 負責執行進入狀態時啟動的工作，再把結果放回佇列。回放使用記錄下來的結果，不會重新發請求。定義和編解碼器必須相容，決策規則要保持純粹，時間和隨機值從外部傳入。圖上有一條邊，並不保證實際執行能走到它。

## 執行 Weather，回到出錯的那一步

```sh
./gradlew :weather:desktopApp:run
```

開啟[範例](examples/weather/README.md)的 Settings，啟用 **Debug panel**，搜尋 **Rome, Italy**。在時間軸上選取 Found，右側會顯示 Action 的內容和變化前後的狀態。

![從 Loading 到 Success](doc/assets/weather-inspector-event.png)

**Graph** 可以查看目前的狀態、計時器和轉移覆蓋情況。

![城市搜尋狀態圖](doc/assets/weather-inspector-graph.png)

![沿時間線回看並繼續執行](doc/assets/weather-time-travel.gif)

**Live** 回到正在執行的 App。用 **Export** 匯出記錄，**Import** 以唯讀模式開啟。即時歷史中的 **Continue from here** 可以一起恢復狀態機和 Decompose 導覽。詳見[錄製與回放](examples/weather/README.md#session-history-and-replay)。

## 模組

| 模組 | 用途 |
|---|---|
| [actron-decompose](actron-decompose/README.md) | 元件生命週期和工作階段恢復 |
| [actron-compose](actron-compose/README.md) | Compose 狀態、事件和待處理效果 |
| [actron-test](actron-test/README.md) | 測試工具與軌跡匯出，僅供測試使用 |
| [actron-statechart](actron-statechart/README.md) | 狀態機 DSL、Store、驗證、圖表與日誌 |
| [actron-diagnostics-sdk](actron-diagnostics-sdk/README.md) | JVM 和 Android 的 OpenTelemetry 與 Sentry 轉接器 |
| [actron-diagnostics-crashlytics](actron-diagnostics-crashlytics/README.md) | Android Crashlytics 轉接器 |
| [actron-persistence](actron-persistence/README.md) | 檢查點編解碼與恢復 |
| [actron-timetravel](actron-timetravel/README.md) | 錄製、回放、檢查點與獨立分支 |
| [actron-timetravel-compose](actron-timetravel-compose/README.md) | 檢查器畫面和多台狀態機的回放控制 |
| [weather](examples/weather/README.md) | 使用即時 API 的 Compose Multiplatform 範例 App |

## 專案與貢獻

Actron 是從 [Koma](https://github.com/koma-kt/koma) 獨立發展而來的分支。Maven 坐標使用 `io.github.roman-n1`，Kotlin 套件名稱以 `actron.` 開頭。領域值和 API 合約採用非空型別，缺失情況由明確的狀態或結果表示。詳見[空值策略](doc/guides/absence-policy.md)。

閱讀[程式碼規範](doc/guides/code-style.md)、[開發說明](AGENTS.md)和 [AI 助手指南](skills/README.md)。執行 `./gradlew jvmTest apiCheck checkDebugGraph` 檢查變更。更多資料見[英文文件](README.md#contributing-and-deeper-reading)。
