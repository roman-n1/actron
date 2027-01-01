# Actron

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [日本語](README.ja.md)

![Actron](doc/assets/actron-chaos-to-order.png)

**面向 Kotlin Multiplatform 的 MVI 库：使用类型化状态机。**

[![Maven Central version](https://img.shields.io/maven-central/v/io.github.roman-n1/actron-statechart)](https://central.sonatype.com/artifact/io.github.roman-n1/actron-statechart)

带有多层 `when` 的 MVI Reducer，往往已经是一台状态机。Actron 用 Kotlin DSL 显式声明状态转换：状态机取代手写 Reducer，`MachineStore` 执行它，UI 发送 Action 并渲染发布的状态。同一份定义也用于生成状态图、场景测试和执行历史。

**[阅读 Medium / ProAndroidDev 原文](https://proandroiddev.com/i-just-wanted-to-improve-mvi-i-ended-up-with-a-state-machine-and-a-time-machine-73aa1d514993)**  
I Just Wanted to Improve MVI. I Ended Up with a State Machine and a Time Machine.

<details>
<summary>其他语言的文章</summary>

- [Русский · Хабр](https://habr.com/ru/articles/1120688/)
- [日本語 · Zenn](https://zenn.dev/roman_yarullin/articles/436034ec7193e0) / [Qiita](https://qiita.com/roman_yarullin/items/96567026af8d8cb1361d)
- [繁體中文 · iT 邦幫忙](https://ithelp.ithome.com.tw/articles/10425930)
- [Deutsch · DEV](https://dev.to/roman_yarullin/ich-wollte-nur-meinen-mvi-reducer-in-kotlin-aufraumen-jetzt-habe-ich-eine-zeitmaschine-4lkb)
- [Español · DEV](https://dev.to/roman_yarullin/solo-queria-ordenar-un-poco-mi-reducer-de-mvi-en-kotlin-y-acabe-construyendo-una-maquina-del-tiempo-4nc6)
- [हिन्दी · DEV](https://dev.to/roman_yarullin/main-to-bs-kotlin-men-apnaa-mvi-reducer-thoddaa-sudhaarnaa-caahtaa-thaa-ab-mere-paas-ttaaim-mshiin-hai-21f8)
- [한국어 · Velog](https://velog.io/@roman_yarullin/Kotlin으로-MVI-리듀서-좀-정리하려다-타임머신까지-만들었습니다)
- [Português do Brasil · TabNews](https://www.tabnews.com.br/romanyarullin/fui-so-dar-uma-arrumada-no-reducer-do-mvi-em-kotlin-e-acabei-fazendo-uma-maquina-do-tempo)

</details>

## 一个实际示例：城市搜索

[Weather](examples/weather/README.md) 是一个 Compose Multiplatform 示例应用。输入城市名，稍等片刻，即可看到搜索结果。下图来自文章，是实际状态机的简化图；完整实现中的 Retry 也会回到 `QueryChanged`。

![文章中的城市搜索状态图：Idle、QueryChanged、Debouncing、Loading、Success、Error](doc/assets/article-city-search-state-machine.png)

`screenMachine` DSL 用 `state` 声明源状态、`on` 指定 Action 类型、`target` 生成下一状态。以下代码节选展示防抖计时器、Repository 调用和成功响应的 guard。完整的 Loading 还处理输入变化和错误。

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

完整实现：[CitySearchMachine.kt](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt)

1. UI 发送 `ChangeQuery`；`QueryChanged` 在输入为空时回到 `Idle`，否则进入 `Debouncing`。
2. 每次修改都会取消上一个计时器。输入停止 350 ms 后，进入 `Loading`。
3. `onEnter` 调用 Repository 并通过 `dispatch` 返回 `Found` 或 `Failed`。Store 先提交状态转换，再启动进入状态时的任务。
4. 加载中修改输入会取消旧任务。Store 拒绝已失效的状态激活产生的结果；命名的 revision guard 也会挡住到达当前处理器的旧结果。
5. UI 根据 `snapshot.context` 渲染 `Success` 或 `Error`。不需要另写 Reducer，也无需在 UI 中处理防抖。

## Inspector 与时光机

在 Weather 设置中打开 **Debug panel**。在时间轴上选中一个 Action，即可查看前后状态、可用的事件数据、字段变化和实际经过的状态图路径。

![Inspector：Found 将状态从 Loading 转换为 Success](doc/assets/weather-inspector-event.png)

![Inspector：高亮显示实际经过的转换](doc/assets/weather-inspector-graph.png)

在已录制的快照间前进或后退，可以看到当时的界面；查看历史不会重新启动网络请求或计时器。导出记录后，请先检查文件中是否含有敏感信息，再将其附到 bug report；共享的显示记录可导入进行只读排查。兼容的类型化记录也可由可信宿主进行回放；实况继续执行需要合适的检查点。[记录与回放契约](examples/weather/README.md#session-history-and-replay)。

![Weather 沿记录的快照回看](doc/assets/weather-time-travel.gif)

从源码检出运行 Weather：

```sh
./gradlew :weather:desktopApp:run
```

## Actron 的主要能力

- **按场景选择状态机。** 扁平状态机、层级与历史、并行区域、状态内子机；多个独立功能可用 `MachineGroup` 组合。[Statechart DSL](actron-statechart/README.md)
- **测试行为。** 类型化场景、转换覆盖率、确定性回放和[有界有限模型检查](actron-test/finite-model-audit.md)。[测试指南](actron-test/statechart-testing.md)
- **可预测的异步执行与空安全。** 状态拥有计时器和挂起任务；Action 顺序处理，用明确的领域类型表达缺失。[执行契约](doc/guides/machine-mvi.md) · [空值策略](doc/guides/absence-policy.md)
- **保留应用架构。** Compose、Decompose、持久化和诊断适配器均为可选。导航、Repository、DI 仍由应用负责。[集成指南](doc/guides/integrating-actron.md)
- **共享记录的隐私保护。** 可选的类型化隐私规则支持字段掩码和一致的身份别名，但不保证匿名性。[记录隐私 API](actron-timetravel/README.md#application-defined-privacy-for-shared-display-files)

## 面向 AI 编程智能体的 MCP Inspector

可选且仅限源码检出的开发者 MCP 提供对已授权会话和兼容类型化记录的**只读**检查。智能体可定位第一个差异；生成回归测试需要可信测试夹具和明确的正确性判据；生成的源码仅可用于经批准的合成测试夹具。它不是生产依赖，也不是通用远程控制 API。[MCP 与 CLI](tooling/actron-mcp/README.md) · [Agent skills](skills/README.md) · [能力地图](doc/guides/capabilities.md)。

无需 MCP 客户端或 SDK，即可导出并通过 CLI 查看关闭的示例记录：

```sh
./gradlew :weather:debugTools:exportWeatherMcpFixture
python3 -S tooling/actron-mcp/cli.py --display-fixture examples/weather/debugTools/build/weather-mcp-fixture/receipt.json trace --after 0 --limit 64
```

生成记录需要正常的 Gradle 工具链；读取仅需 Python 标准库。结果显示 Loading → Success 与明确的观测缺失。关闭的显示记录仅供阅读，不可执行类型化回放或生成回归测试源码；类型化回放需要独立的可信应用宿主。[CLI / MCP 工具](tooling/actron-mcp/README.md)。

## 支持的操作系统与验证范围

运行时不依赖 UI 框架：Android、iOS、桌面（macOS、Windows、Linux）、JS/Wasm 浏览器，以及其他无界面目标。Aurora OS、OpenHarmony/HarmonyOS NEXT、KasperskyOS 和部分 Linux 发行版也有实验性验证，但并不等于单独发布的系统支持。[详细平台矩阵](doc/guides/platform-support.md)。

<details>
<summary>完整平台与验证表</summary>

运行时不依赖 UI 框架。以下区分常规发布目标/仓库验证与额外的实验性验证；具体模块及版本请参见[平台矩阵](doc/guides/platform-support.md)。

| 系统 / 目标 | 验证范围 |
|---|---|
| Android | JVM、Compose，真实模拟器上的生命周期和进程恢复 |
| iOS | Native 编译与模拟器运行，不代表真机验证 |
| macOS、Windows、Linux | JVM Desktop；Native macOS Arm64、Windows x64、Linux x64/Arm64（Arm64 消费者仅编译） |
| 浏览器 | Kotlin/JS、Wasm JS；Chromium、Safari 及移动 Safari 模拟器和 JS 回退 |
| WASI、tvOS、watchOS | 无界面目标；WASI 在 Node 上运行，TV/watch 消费者编译检查 |
| Aurora OS | 实验性：ARM64 Compose 模拟器通过；x64 核心运行，Qt/Silica UI 未确认 |
| OpenHarmony / HarmonyOS NEXT | 实验性：OpenHarmony ARM64 Compose、ArkUI 已运行；Huawei NEXT HAP 已构建，未确认设备运行 |
| KasperskyOS | 实验性：ARM64 客体通过 Kotlin/JS + QuickJS/C 桥接；Raspberry Pi UI 安装包已构建，未上板运行 |
| ALT Linux / openEuler | 实验性：Linux x64 Native 核心在客体系统运行，UI 未确认 |
| Astra Linux SE 1.8.7 | 实验性：官方 UBI x64 用户空间、共享宿主内核中 Native 核心通过，无桌面或独立内核验证 |
| RED OS / ROSA Linux | 尚未验证 |

实验性结果不代表存在独立发布的操作系统专用产物，也不保证所有 UI 框架。详见[实验平台证据](doc/guides/platform-support.md#experimental-operating-system-evidence)。

</details>

## 安装

从 Maven Central 选择已发布的 [Actron BOM](https://central.sonatype.com/artifact/io.github.roman-n1/actron-bom)，只添加需要的模块。文章示例基于当前源码。Inspector 仅用于开发/调试，不应进入 release 产物。[物理隔离](doc/guides/release-boundary.md)。

<details>
<summary>Gradle 完整配置（KMP、Android、debug/release）</summary>

在仓库配置中加入 `mavenCentral()`，在 [Maven Central](https://central.sonatype.com/artifact/io.github.roman-n1/actron-bom) 选择已发布的 BOM 版本。BOM 只统一版本，不会自动引入任何模块，也不会配置 Kotlin、Gradle 或 AGP 版本。发布标签中的版本目录和 Gradle Wrapper 是经过验证的配置，并非最低要求。使用不同工具链时，请运行[宿主工具链验证](verification/published-consumer/README.md#host-toolchain-profile)，再构建和测试实际的发布应用。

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

### Android 应用的 release 和 debug 配置

以下配置放在 Android 应用模块（不是共享 KMP 库模块）；Inspector 仅在 debug 中启用。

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

只开发 Android 时，把依赖写在应用模块的 `dependencies` 中。本文示例对应当前源码。在应用的 `settings.gradle.kts` 中加入 `includeBuild("../actron")` 即可使用相邻目录里的源码。各模块的目标平台和 CI 覆盖范围见[平台支持表](doc/guides/platform-support.md)。

Android 发布版只在 `implementation` 中添加需要的运行时模块；Inspector 仅在 Android 应用模块（`:app` 或 `:androidApp`）中使用 `debugImplementation`，集成代码放在 `src/debug`，`actron-test` 只放在测试源集中。不要把调试工具放入 `commonMain`、共享 KMP 库的 `androidMain` 或发布版。参见[完整的 BOM / release / debug 配置](README.md#installation)和[物理隔离检查](doc/guides/release-boundary.md)。

</details>

<details>
<summary>可运行的 Kotlin 快速入门与组件生命周期</summary>

## 从计数器开始

计数器只有一种状态，变的是数字。`on` 声明能处理的 Action，`target` 返回完整的新状态。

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

普通界面可以直接通过 `MachineStore { ... }` 声明。需要重用定义、独立测试纯决策或录制时，使用相同规则的 `screenMachine`，并通过 `MachineStore(machine = counterMachine, context = CounterState(), scope = scope)` 创建 Store。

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

在所有者的生命周期内只创建一次 Store。`store.dispatch(CounterAction.Increment)` 将操作入队，并启动尚未启动的惰性 Store。调用返回时，状态可能还没更新。订阅 `store.state` 读取快照，销毁时关闭 Store。`Nothing` 表示没有一次性事件。

在 Compose 中导入 `actron.compose.collectAsUiState` 和 `androidx.compose.runtime.getValue`，用 `val snapshot by store.state.collectAsUiState()` 在主线程收集状态。平台需要提供 `Dispatchers.Main`。每台状态机按顺序处理输入，使用线程池时执行线程可能变化。详见[线程与生命周期](doc/guides/machine-mvi.md)。


## 组件重建时怎么办？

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

使用 [Decompose](actron-decompose/README.md) 时，InstanceKeeper 持有 Store 和入口任务的协程作用域。重建组件时会复用它们，销毁 InstanceKeeper 时才关闭。入口任务不要捕获旧组件或它的生命周期作用域。

</details>

<details>
<summary>模块参考与贡献指南</summary>

## 模块

| 模块 | 用途 |
|---|---|
| [actron-bom](build-logic/README.md#version-alignment-bom) | 仅版本约束，不自动引入运行时或调试模块 |
| [actron-decompose](actron-decompose/README.md) | 组件生命周期和会话恢复 |
| [actron-compose](actron-compose/README.md) | Compose 状态、事件和待处理效果 |
| [actron-test](actron-test/README.md) | 测试工具与轨迹导出，仅供测试使用 |
| [actron-statechart](actron-statechart/README.md) | 状态机 DSL、Store、验证、图表与日志 |
| [actron-diagnostics-sdk](actron-diagnostics-sdk/README.md) | JVM 和 Android 的 OpenTelemetry 与 Sentry 适配器 |
| [actron-diagnostics-crashlytics](actron-diagnostics-crashlytics/README.md) | Android Crashlytics 适配器 |
| [actron-persistence](actron-persistence/README.md) | 检查点编解码与恢复 |
| [actron-timetravel](actron-timetravel/README.md) | 录制、回放、检查点与独立分支 |
| [actron-timetravel-compose](actron-timetravel-compose/README.md) | 检查器界面和多台状态机的回放控制 |
| [weather](examples/weather/README.md) | 使用实时 API 的 Compose Multiplatform 示例应用 |

## 项目与贡献

Actron 是从 [Koma](https://github.com/koma-kt/koma) 独立发展而来的分支。Maven 坐标使用 `io.github.roman-n1`，Kotlin 包名以 `actron.` 开头。领域值和 API 合约采用非空类型，缺失情况由明确的状态或结果表示。详见[空值策略](doc/guides/absence-policy.md)。

阅读[代码规范](doc/guides/code-style.md)、[开发说明](AGENTS.md)和 [AI 助手指南](skills/README.md)。运行 `./gradlew jvmTest apiCheck checkDebugGraph` 检查改动。更多资料见[英文文档](README.md#contributing-and-deeper-reading)和 [1.x API 稳定性与兼容性（英文）](doc/guides/api-stability.md)。

</details>

Actron 由 [Koma](https://github.com/koma-kt/koma) 独立分支发展而来。感谢 Hiroyuki Kusu 和 Koma 的贡献者。
