# Actron

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [日本語](README.ja.md)

![Actron](doc/assets/actron-chaos-to-order.png)

[![Maven Central version](https://img.shields.io/maven-central/v/io.github.roman-n1/actron-statechart)](https://central.sonatype.com/artifact/io.github.roman-n1/actron-statechart)

**用 Kotlin 的类型系统描述状态机，为 Kotlin Multiplatform 应用实现 MVI。**

写城市搜索时，用户已经输入了 Novosibirsk，Moscow 的结果才回来。该取消哪次请求？旧结果还能改界面吗？在 Actron 里，这些规则跟状态写在一起。同一份定义可以直接运行、生成状态图、做测试，还能用来回放问题现场。

界面通过 `dispatch` 发送 Action，读取 `snapshot.context`。状态机决定下一步，Store 按接收顺序处理 Action，提交状态后再执行挂起操作。导航、数据仓库和依赖注入由应用负责。

[从 MVI 到“时光机”：用 Actron 回放一次城市搜索（iT 邦幫忙，繁体中文）](https://ithelp.ithome.com.tw/articles/10425930)。文章以 Weather 为例，介绍如何忽略过期的搜索结果，以及如何在不重新发送请求的情况下回放界面状态。

## Actron 的主要能力

- **同一份模型驱动运行和工具。** 类型化的状态转换就是数据，可用于 Store、状态图、诊断、覆盖率和基于模型的测试。支持简单界面、嵌套/并行状态机及状态机组。
- **可预测的异步执行。** Store 按接收顺序处理已接纳的 Action；进入状态时启动的任务和定时器都有明确的所有者，离开状态时取消任务，拒绝过期的命令结果。
- **调试真实行为。** Inspector 显示转换前后的状态、命令因果关系与观测缺失；记录、逐步查看、比较和回放时不会重新执行真实 I/O。可选的类型化记录隐私规则支持脱敏和一致的身份别名，便于共享。
- **测试行为，而不只是代码行。** [类型化场景和模型测试](actron-test/statechart-testing.md)、[有限模型审计](actron-test/finite-model-audit.md)及确定性回放提供可复现的反例；有限范围的审计不等于任意应用的完整证明。
- **保留应用架构。** Compose、Decompose、检查点持久化、Android Navigation 3 和诊断适配器均可选；普通发布产物不包含开发者通信通道。
- **与 AI 智能体协作。** [MCP Inspector](tooling/actron-mcp/README.md)、[无需 MCP SDK 的 CLI](tooling/actron-mcp/README.md#inspect-the-closed-display-without-mcp)、[智能体 Skills](skills/README.md)和 [Actron Split](tooling/intellij-plugin/README.md)让工具使用同一份模型。

## 支持的操作系统与验证范围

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

## 面向 AI 编程智能体的 MCP Inspector

**检查状态机行为，定位第一个差异，并从记录中复现错误。**
开发者 MCP 服务器将 Inspector 和类型化回放接入结构化、只读的工具：

- 观察受支持且经所有者明确授权的实时开发会话，检查已提交的状态、转换和观测缺失。通过独立的因果决策记录追踪命令、定时器和过期结果。
- 导入测试人员选定的类型化记录，针对明确注册的状态机定义和版本逐步验证。即使脱敏显示相同，也能识别上下文或 effect 的差异类型。
- 可信的应用测试夹具提供明确的正确性判据时，可获取可执行的回归测试；生成的源码仅可用于经批准的合成测试夹具，发现差异本身不代表哪种行为正确。

从源码检出后运行 `./gradlew :weather:debugTools:runOfflineWeatherInspector`，选择 **Start QA typed recording**，用合成数据执行搜索，预览所选记录并确认保存到本地。[开发者回放指南](verification/developer-replay/README.md) 介绍如何指定该文件和注册应用自己的状态机；参见 [MCP 服务器设置和工具](tooling/actron-mcp/README.md)。

这是仅限源码检出、显式选择启用的开发工具，不是已发布的运行时依赖。MCP 的常规版本为只读；脱敏显示记录不能直接执行回放，原始类型化记录应作为应用数据加以保护。

无需 MCP 客户端或 SDK，即可导出并通过 CLI 查看关闭的示例记录：

```sh
./gradlew :weather:debugTools:exportWeatherMcpFixture
python3 -S tooling/actron-mcp/cli.py --display-fixture examples/weather/debugTools/build/weather-mcp-fixture/receipt.json trace --after 0 --limit 64
```

生成记录需要正常的 Gradle 工具链；读取仅需 Python 标准库。结果显示 Loading → Success 与明确的观测缺失。关闭的显示记录仅供阅读，不可执行类型化回放或生成回归测试源码；类型化回放需要独立的可信应用宿主。[CLI / MCP 工具](tooling/actron-mcp/README.md)。

独立的[受保护操作验证](verification/inspector-action-transport-fixture/README.md)在隔离的调试 JVM 运行时验证另行授权的类型化操作和准确回执。它不是已发布的应用控制 API，不在 BOM 中，普通 release 二进制不含该通信或控制代码。

## 安装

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

## 搜索框里的防抖和取消

[Weather 的城市搜索](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt)把计时器交给状态机。用户停止输入 350 毫秒后才开始搜索。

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

如果用户继续输入，离开 `Debouncing` 就会取消计时器。如果计时器先到期，Store 先提交 `Loading`，然后执行它的 `onEnter`。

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

[requestAction](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/core/mvi/RequestAction.kt) 保留协程取消语义，把请求失败转换成 Action。离开 `Loading` 会取消请求，Store 也会忽略失效的入口任务返回的结果。恢复时，未完成的入口任务从保存的状态重新开始。

还有一种情况：旧结果已经到了当前处理器。用 `revision` 核对它属于哪次搜索。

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

`guard` 和 `target` 同步执行。源状态的具体类型在规则中可用，访问 `query` 无需强制转换。`target` 的返回类型决定图上的目标节点。显式 ID 可以在类改名后保持节点标识稳定。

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

只发一次的事件用 `store.event`。如果界面重建后仍要处理某个效果，可以启用保留机制，处理完成后[确认消费](actron-compose/pending-effects.md#collect-and-acknowledge)。已有应用可以从[接入指南](doc/guides/integrating-actron.md)开始。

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

## 一个界面需要几台状态机？

- 查询内容、计数等数据用字段表示。允许的操作或任务生命周期发生变化时，再拆成不同状态。
- 退出账号时要一起离开聊天和连接状态，可以用[层级与历史](actron-statechart/README.md#typed-hierarchy-history-and-completion)。
- 连接状态和上传进度各自变化，但要共享同一份快照，可以用[并行区域](actron-statechart/README.md#typed-parallel-regions)。
- [天气界面](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/app/assembly/WeatherMachines.kt)用 `MachineGroup` 连接页面和三张卡片。路由把刷新事件转换成各自的 Action。每台机器有自己的队列，跨机器提交不具备原子性。需要父子流程在同一份快照中原子更新时，使用[子状态机](actron-statechart/README.md#state-local-typed-invocation)。

## 先决定，再执行 I/O

`Machine.decide` 接收快照和输入，返回包含命令、计时器变化和效果的决策。下面的测试不需要启动 Store 或协程。

```kotlin
val started = counterMachine.decide(
    counterMachine.initialSnapshot(CounterState()), MachineInput.Start(MachineTime.Zero),
)
val incremented = counterMachine.decide(
    started.snapshot, MachineInput.Dispatch(CounterAction.Increment, MachineTime.Zero),
)
// incremented.snapshot.context.count == 1; no Store or I/O was started.
```

`MachineStore` 负责执行入口任务，再把结果放回队列。回放使用记录下来的结果，不会重新发请求。定义和编解码器必须兼容，决策规则要保持纯粹，时间和随机值从外部传入。图上有一条边，并不保证实际运行能走到它。

## 运行 Weather，回到出错的那一步

```sh
./gradlew :weather:desktopApp:run
```

打开[示例](examples/weather/README.md)的 Settings，启用 **Debug panel**，搜索 **Rome, Italy**。选中时间线上的 Found，右侧会显示 Action 的内容和变化前后的状态。

![从 Loading 到 Success](doc/assets/weather-inspector-event.png)

**Graph** 可以查看当前状态、计时器和转移覆盖情况。

![城市搜索状态图](doc/assets/weather-inspector-graph.png)

![沿时间线回看并继续运行](doc/assets/weather-time-travel.gif)

**Live** 回到正在运行的应用。用 **Export** 导出记录，**Import** 以只读模式打开。实时历史中的 **Continue from here** 可以一起恢复状态机和 Decompose 导航。详见[录制与回放](examples/weather/README.md#session-history-and-replay)。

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

阅读[代码规范](doc/guides/code-style.md)、[开发说明](AGENTS.md)和 [AI 助手指南](skills/README.md)。运行 `./gradlew jvmTest apiCheck checkDebugGraph` 检查改动。更多资料见[英文文档](README.md#contributing-and-deeper-reading)。
