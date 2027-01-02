# Actron

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [日本語](README.ja.md)

![Actron](doc/assets/actron-chaos-to-order.png)

**適用於 Kotlin Multiplatform 的 MVI 程式庫：使用型別化的狀態機。**

[![Maven Central version](https://img.shields.io/maven-central/v/io.github.roman-n1/actron-statechart)](https://central.sonatype.com/artifact/io.github.roman-n1/actron-statechart)

具有多層 `when` 的 MVI Reducer，往往已經是一台狀態機。Actron 用 Kotlin DSL 明確宣告狀態轉換：狀態機取代手寫 Reducer，`MachineStore` 執行它，UI 送出 Action 並呈現發佈的狀態。同一份定義也用於產生狀態圖、情境測試和執行歷史。

**[閱讀 Medium / ProAndroidDev 原文](https://proandroiddev.com/i-just-wanted-to-improve-mvi-i-ended-up-with-a-state-machine-and-a-time-machine-73aa1d514993)**  
I Just Wanted to Improve MVI. I Ended Up with a State Machine and a Time Machine.

<details>
<summary>其他語言的文章</summary>

- [Русский · Хабр](https://habr.com/ru/articles/1120688/)
- [日本語 · Zenn](https://zenn.dev/roman_yarullin/articles/436034ec7193e0) / [Qiita](https://qiita.com/roman_yarullin/items/96567026af8d8cb1361d)
- [繁體中文 · iT 邦幫忙](https://ithelp.ithome.com.tw/articles/10425930)
- [Deutsch · DEV](https://dev.to/roman_yarullin/ich-wollte-nur-meinen-mvi-reducer-in-kotlin-aufraumen-jetzt-habe-ich-eine-zeitmaschine-4lkb)
- [Español · DEV](https://dev.to/roman_yarullin/solo-queria-ordenar-un-poco-mi-reducer-de-mvi-en-kotlin-y-acabe-construyendo-una-maquina-del-tiempo-4nc6)
- [हिन्दी · DEV](https://dev.to/roman_yarullin/main-to-bs-kotlin-men-apnaa-mvi-reducer-thoddaa-sudhaarnaa-caahtaa-thaa-ab-mere-paas-ttaaim-mshiin-hai-21f8)
- [한국어 · Velog](https://velog.io/@roman_yarullin/Kotlin으로-MVI-리듀서-좀-정리하려다-타임머신까지-만들었습니다)
- [Português do Brasil · TabNews](https://www.tabnews.com.br/romanyarullin/fui-so-dar-uma-arrumada-no-reducer-do-mvi-em-kotlin-e-acabei-fazendo-uma-maquina-do-tempo)

</details>

## 一個實際範例：城市搜尋

[Weather](examples/weather/README.md) 是 Compose Multiplatform 範例 App。輸入城市名稱，稍等片刻，即可看到搜尋結果。下圖來自文章，是實際狀態機的簡化圖；完整實作中的 Retry 也會回到 `QueryChanged`。

![文章中的城市搜尋狀態圖：Idle、QueryChanged、Debouncing、Loading、Success、Error](doc/assets/article-city-search-state-machine.png)

`screenMachine` DSL 用 `state` 宣告來源狀態、`on` 指定 Action 型別、`target` 產生下一個狀態。以下程式碼節選示範 debounce 計時器、Repository 呼叫和成功回應的 guard。完整的 Loading 也處理輸入變化與錯誤。

```kotlin
state<CitySearchState.Debouncing>(id = StateId("Debouncing")) {
    on<CitySearchAction.ChangeQuery> {
        target { action ->
            CitySearchState.QueryChanged(query = action.query, revision = state.revision + 1)
        }
    }
    after(350.milliseconds) {
        target { CitySearchState.Loading(query = state.query, revision = state.revision) }
    }
}

state<CitySearchState.Loading>(id = StateId("Loading")) {
    onEnter {
        val result =
            requestAction<CitySearchAction>(
                onFailure = { CitySearchAction.Failed(state.revision, "Could not load cities. Try again.") },
            ) {
                CitySearchAction.Found(state.revision, repository.search(state.query.trim()))
            }
        dispatch(result)
    }
    on<CitySearchAction.Found> {
        guard("search-found-revision", "Results belong to an older search") { action ->
            action.revision == state.revision
        }
        target { action ->
            CitySearchState.Success(state.query, state.revision, results = action.results)
        }
    }
}
```

完整實作：[CitySearchMachine.kt](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt)

1. UI 送出 `ChangeQuery`；`QueryChanged` 在輸入為空時回到 `Idle`，否則進入 `Debouncing`。
2. 每次修改都會取消上一個計時器。輸入停止 350 ms 後，進入 `Loading`。
3. `onEnter` 呼叫 Repository 並透過 `dispatch` 回傳 `Found` 或 `Failed`。Store 先提交狀態轉換，再啟動進入狀態時的工作。
4. 載入中修改輸入會取消舊工作。Store 拒絕已失效的狀態啟用所產生的結果；具名的 revision guard 也會擋住進入目前處理器的舊結果。
5. UI 根據 `snapshot.context` 呈現 `Success` 或 `Error`。不需要另寫 Reducer，也不需要在 UI 中處理 debounce。

## Inspector 與時光機

在 Weather 設定中開啟 **Debug panel**。在時間軸選取一個 Action，即可查看前後狀態、可用的事件資料、欄位變化與實際經過的狀態圖路徑。

![Inspector：Found 將狀態從 Loading 轉換為 Success](doc/assets/weather-inspector-event.png)

![Inspector：醒目標示實際經過的轉換](doc/assets/weather-inspector-graph.png)

在已錄製的快照間前進或後退，可以看到當時的畫面；檢視歷史不會重新啟動網路請求或計時器。匯出記錄後，請先檢查檔案是否含有敏感資訊，再附到 bug report；共享的顯示記錄可匯入以唯讀方式調查。相容的型別化記錄也可由可信宿主重播；即時繼續執行需要適當的檢查點。[記錄與重播契約](examples/weather/README.md#session-history-and-replay)。

![Weather 沿記錄的快照回看](doc/assets/weather-time-travel.gif)

從原始碼檢出後執行 Weather：

```sh
./gradlew :weather:desktopApp:run
```

## Actron 的主要能力

- **依情境選擇狀態機。** 扁平狀態機、階層與歷史、平行區域、狀態內子機；多個獨立功能可用 `MachineGroup` 組合。[Statechart DSL](actron-statechart/README.md)
- **測試行為。** 型別化情境、狀態轉換覆蓋率、確定性重播和[有界有限模型檢查](actron-test/finite-model-audit.md)。[測試指南](actron-test/statechart-testing.md)
- **可預測的非同步執行與 null 安全。** 狀態擁有計時器和可暫停工作；Action 依序處理，以明確的領域型別表達缺失。[執行契約](doc/guides/machine-mvi.md) · [空值策略](doc/guides/absence-policy.md)
- **保留應用程式架構。** Compose、Decompose、持久化與診斷轉接器皆為選用。導覽、Repository、DI 仍由 App 負責。[整合指南](doc/guides/integrating-actron.md)
- **共享記錄的隱私保護。** 選用的型別化隱私規則支援欄位遮罩和一致的身分別名，但不保證匿名性。[記錄隱私 API](actron-timetravel/README.md#application-defined-privacy-for-shared-display-files)

## 面向 AI 程式開發代理的 MCP Inspector

選用且僅限原始碼檢出的開發者 MCP 提供對已授權工作階段和相容型別化記錄的**唯讀**檢查。代理可找出第一個差異；產生迴歸測試需要可信測試夾具與明確的正確性判準；產生的原始碼僅可用於經核准的合成測試夾具。它不是正式環境的相依套件，也不是通用遠端控制 API。[MCP 與 CLI](tooling/actron-mcp/README.md) · [Agent skills](skills/README.md) · [能力地圖](doc/guides/capabilities.md)。

不需 MCP 用戶端或 SDK，即可匯出並透過 CLI 查看已關閉的範例記錄：

```sh
./gradlew :weather:debugTools:exportWeatherMcpFixture
python3 -S tooling/actron-mcp/cli.py --display-fixture examples/weather/debugTools/build/weather-mcp-fixture/receipt.json trace --after 0 --limit 64
```

產生記錄需要一般 Gradle 工具鏈；讀取只需 Python 標準函式庫。結果顯示 Loading → Success 與明確的觀測缺漏。已關閉的顯示記錄僅供閱讀，不可執行型別化重播或產生迴歸測試原始碼；型別化重播需要獨立的可信應用程式宿主。[CLI / MCP 工具](tooling/actron-mcp/README.md)。

## 支援的作業系統與驗證範圍

執行階段不依賴 UI 框架：Android、iOS、桌面（macOS、Windows、Linux）、JS/Wasm 瀏覽器及其他無介面目標。Aurora OS、OpenHarmony/HarmonyOS NEXT、KasperskyOS 及部分 Linux 發行版也有實驗性驗證，但不代表已發佈作業系統專用產物。[詳細平台支援表](doc/guides/platform-support.md)。

<details>
<summary>完整平台與驗證表</summary>

執行階段不依賴 UI 框架。下表區分常規發佈目標/儲存庫驗證與實驗性驗證；詳細模組及版本請參閱[平台支援表](doc/guides/platform-support.md)。

| 系統 / 目標 | 驗證範圍 |
|---|---|
| Android | JVM、Compose，真實模擬器的生命週期與程序復原 |
| iOS | Native 編譯與模擬器執行，不代表實體裝置驗證 |
| macOS、Windows、Linux | JVM Desktop；Native macOS Arm64、Windows x64、Linux x64/Arm64（Arm64 消費者僅編譯） |
| 瀏覽器 | Kotlin/JS、Wasm JS；Chromium、Safari 及行動 Safari 模擬器與 JS fallback |
| WASI、tvOS、watchOS | 無介面目標；WASI 在 Node 執行，TV/watch 消費者編譯檢查 |
| Aurora OS | 實驗性：ARM64 Compose 模擬器通過；x64 核心執行，Qt/Silica UI 未確認 |
| OpenHarmony / HarmonyOS NEXT | 實驗性：OpenHarmony ARM64 Compose、ArkUI 已執行；Huawei NEXT HAP 已建置，未確認裝置執行 |
| KasperskyOS | 實驗性：ARM64 客體透過 Kotlin/JS + QuickJS/C 橋接；Raspberry Pi UI 安裝套件已建置，未在板子上執行 |
| ALT Linux / openEuler | 實驗性：Linux x64 Native 核心在客體系統執行，UI 未確認 |
| Astra Linux SE 1.8.7 | 實驗性：官方 UBI x64 使用者空間、共用宿主核心中 Native 核心通過，無桌面或獨立核心驗證 |
| RED OS / ROSA Linux | 尚未驗證 |

實驗性結果不代表獨立發佈了作業系統專用產物，也不保證所有 UI 框架。詳見[實驗平台證據](doc/guides/platform-support.md#experimental-operating-system-evidence)。

</details>

## 安裝

從 Maven Central 選擇已發佈的 [Actron BOM](https://central.sonatype.com/artifact/io.github.roman-n1/actron-bom)，只加入需要的模組。文章範例依目前原始碼。Inspector 僅供開發/除錯，不應進入 release 產物。[實體隔離](doc/guides/release-boundary.md)。

<details>
<summary>Gradle 完整設定（KMP、Android、debug/release）</summary>

在 Gradle 的 `repositories` 區塊中加入 `mavenCentral()`，在 [Maven Central](https://central.sonatype.com/artifact/io.github.roman-n1/actron-bom) 選擇已發佈的 BOM 版本。BOM 只統一版本，不會自動引入任何模組，也不會設定 Kotlin、Gradle 或 AGP 版本。發佈標籤中的版本目錄和 Gradle Wrapper 是經過驗證的組態，並非最低需求。使用不同工具鏈時，請執行[宿主工具鏈驗證](verification/published-consumer/README.md#host-toolchain-profile)，再建置並測試實際的發佈應用程式。

```kotlin
// Kotlin Multiplatform build.gradle.kts in your application
val actronVersion = "VERSION_FROM_MAVEN_CENTRAL"
val actronBom = "io.github.roman-n1:actron-bom:$actronVersion"

kotlin {
    sourceSets {
        commonMain.dependencies {
            implementation(project.dependencies.platform(actronBom))
            implementation("io.github.roman-n1:actron-statechart")
            // Optional production integrations:
            // implementation("io.github.roman-n1:actron-compose")
            // implementation("io.github.roman-n1:actron-decompose")
            // implementation("io.github.roman-n1:actron-persistence")
        }
        commonTest.dependencies {
            implementation(project.dependencies.platform(actronBom))
            implementation("io.github.roman-n1:actron-test")
        }
    }
}
```

### Android App 的 release 與 debug 設定

以下組態放在 Android App 模組（不是共享 KMP 程式庫模組）；Inspector 僅在 debug 中啟用。

```kotlin
// Android application build.gradle.kts
val actronVersion = "VERSION_FROM_MAVEN_CENTRAL"
val actronBom = "io.github.roman-n1:actron-bom:$actronVersion"

dependencies {
    implementation(platform(actronBom))
    implementation("io.github.roman-n1:actron-statechart")
    implementation("io.github.roman-n1:actron-compose") // if using Compose
    // implementation("io.github.roman-n1:actron-decompose") // optional
    // implementation("io.github.roman-n1:actron-persistence") // optional

    debugImplementation(platform(actronBom))
    debugImplementation("io.github.roman-n1:actron-timetravel-compose")

    testImplementation(platform(actronBom))
    testImplementation("io.github.roman-n1:actron-test")
}
```

只開發 Android 時，把相依套件寫在 App 模組的 `dependencies` 中。本文範例對應目前的原始碼。在 App 的 `settings.gradle.kts` 中加入 `includeBuild("../actron")` 即可使用相鄰目錄裡的原始碼。各模組的目標平台和 CI 覆蓋範圍見[平台支援表](doc/guides/platform-support.md)。

Android 發佈版只在 `implementation` 中加入需要的執行階段模組；Inspector 僅在 Android App 模組（`:app` 或 `:androidApp`）中使用 `debugImplementation`，整合程式碼放在 `src/debug`，`actron-test` 僅放在測試來源集中。不要把除錯工具放入 `commonMain`、共享 KMP 程式庫的 `androidMain` 或發佈版。請參閱[完整的 BOM / release / debug 設定](README.md#installation)與[實體隔離檢查](doc/guides/release-boundary.md)。

</details>

<details>
<summary>可執行的 Kotlin 快速入門與元件生命週期</summary>

## 從計數器開始

計數器只有一種狀態，變的是數字。`on` 宣告能處理的 Action，`target` 回傳完整的新狀態。

```kotlin
import actron.core.Action
import actron.statechart.machine.*
import kotlinx.coroutines.CoroutineScope

data class CounterState(val count: Int = 0)
sealed interface CounterAction : Action {
    data object Increment : CounterAction
    data object Decrement : CounterAction
}

fun counterStore(scope: CoroutineScope) =
    MachineStore<CounterState, CounterAction, Nothing>(
        id = DefinitionId("counter"),
        version = DefinitionVersion("1"),
        initial = CounterState(),
        scope = scope,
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
```

一般畫面可直接透過 `MachineStore { ... }` 宣告。需要重用定義、獨立測試純決策或錄製時，使用相同規則的 `screenMachine`，並以 `MachineStore(machine = counterMachine, context = CounterState(), scope = scope)` 建立 Store。

```kotlin
import actron.statechart.machine.*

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
```

在所有者的生命週期內只建立一次 Store。`store.dispatch(CounterAction.Increment)` 將操作加入佇列，若設定為延遲啟動，這時才會啟動 Store。呼叫結束時，狀態可能還沒更新。訂閱 `store.state` 讀取快照，銷毀時關閉 Store。`Nothing` 表示沒有一次性事件。

在 Compose 中匯入 `actron.compose.collectAsUiState` 和 `androidx.compose.runtime.getValue`，用 `val snapshot by store.state.collectAsUiState()` 在主執行緒收集狀態。平台需要提供 `Dispatchers.Main`。每台狀態機按順序處理輸入，使用執行緒池時執行執行緒可能變化。詳見[執行緒與生命週期](doc/guides/machine-mvi.md)。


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

</details>

<details>
<summary>模組參考與貢獻指南</summary>

## 模組

| 模組 | 用途 |
|---|---|
| [actron-bom](build-logic/README.md#version-alignment-bom) | 僅版本約束，不自動引入執行階段或除錯模組 |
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

閱讀[程式碼規範](doc/guides/code-style.md)、[開發說明](AGENTS.md)和 [AI 助手指南](skills/README.md)。執行 `./gradlew jvmTest apiCheck checkDebugGraph` 檢查變更。更多資料見[英文文件](README.md#contributing-and-deeper-reading)和 [1.x API 穩定性與相容性（英文）](doc/guides/api-stability.md)。

</details>

Actron 從 [Koma](https://github.com/koma-kt/koma) 獨立分支發展而來。感謝 Hiroyuki Kusu 和 Koma 的貢獻者。
