# Actron

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [日本語](README.ja.md)

![Actron](doc/assets/actron-chaos-to-order.png)

[![Maven Central version](https://img.shields.io/maven-central/v/io.github.roman-n1/actron-statechart)](https://central.sonatype.com/artifact/io.github.roman-n1/actron-statechart)

**Kotlin Multiplatform 向けの MVI ライブラリ。状態と遷移を Kotlin の型で表現します。**

検索欄にはもう Novosibirsk と入力したのに、今ごろ Moscow の検索結果が返ってきた。前のリクエストはいつキャンセルすればいいのか。届いてしまった結果はどう扱うのか。Actron では、こうしたルールをステートマシンに記述します。同じ定義を実行、作図、テスト、記録の再生に使えます。

UI は `dispatch` でアクションを送り、`snapshot.context` を読み取ります。次の状態を決めるのはステートマシンです。Store はアクションを受け付けた順に処理し、状態を確定してから非同期処理を開始します。画面遷移、リポジトリ、DI はアプリ側で管理します。

「[MVI をちょっと改善するつもりが、ステートマシンとタイムマシンまで作ってしまった](https://zenn.dev/roman_yarullin/articles/436034ec7193e0)」では、Weather の都市検索を例に、古い検索結果をどう弾くか、画面を巻き戻して何が起きたかをどう調べるかを紹介しています。[Qiita でも読めます](https://qiita.com/roman_yarullin/items/96567026af8d8cb1361d)。

## Actron の主な機能

- **一つのモデルを実行とツールに。** 型付き遷移をデータとして扱い、同じ定義から Store、状態図、診断、カバレッジ、モデルベーステストを実行します。単純な画面から階層・並行ステートマシンやグループまで対応します。
- **予測可能な非同期処理。** Store は受理したアクションを順に処理します。処理やタイマーの所有者を明確にし、状態や所有者の終了時にキャンセルして古いコマンド結果を拒否します。
- **実際に起きたことを調べる。** Inspector で遷移前後の状態、コマンドの因果関係、観測の欠落を確認できます。記録、ステップ実行、比較、リプレイ時に実際の I/O を再実行しません。任意の型付き記録プライバシールールで、共有時のマスキングや一貫した識別子の別名を利用できます。
- **コード行ではなく振る舞いをテスト。** [型付きシナリオとモデルベーステスト](actron-test/statechart-testing.md)、[有限モデル監査](actron-test/finite-model-audit.md)、決定的リプレイで再現可能な反例を得られます。有限範囲の監査は任意のアプリの完全な証明ではありません。
- **アプリの設計を維持。** Compose、Decompose、チェックポイント永続化、Android Navigation 3、診断アダプターは任意です。通常のリリース成果物に開発者用通信経路は含まれません。
- **AI エージェントと連携。** [MCP Inspector](tooling/actron-mcp/README.md)、[MCP SDK 不要の CLI](tooling/actron-mcp/README.md#inspect-the-closed-display-without-mcp)、[エージェント向け Skills](skills/README.md)、[Actron Split](tooling/intellij-plugin/README.md) が同じモデルを活用します。

## 対応 OS と検証範囲

実行時ライブラリは UI フレームワークに依存しません。通常の公開ターゲット・リポジトリでの検証と、実験的な検証結果を区別しています。モジュールやバージョンごとの詳細は[ターゲット一覧](doc/guides/platform-support.md)を参照してください。

| OS / ターゲット | 検証範囲 |
|---|---|
| Android | JVM、Compose、実エミュレーターでのライフサイクルとプロセス復元 |
| iOS | Native コンパイルとシミュレーター実行、実機の確認ではない |
| macOS、Windows、Linux | JVM Desktop、Native macOS Arm64、Windows x64、Linux x64/Arm64（Arm64 の利用側はコンパイル確認） |
| ブラウザー | Kotlin/JS、Wasm JS、Chromium、Safari、モバイル Safari シミュレーターと JS フォールバック |
| WASI、tvOS、watchOS | UI なしのターゲット。WASI は Node で実行、TV/watch 利用側のコンパイル確認 |
| Aurora OS | 実験的：ARM64 Compose エミュレーター、x64 コアの実行確認。Qt/Silica UI は未確認 |
| OpenHarmony / HarmonyOS NEXT | 実験的：OpenHarmony ARM64 Compose、ArkUI を実行。Huawei NEXT HAP のビルド済み、デバイス実行は未確認 |
| KasperskyOS | 実験的：ARM64 ゲスト上の Kotlin/JS + QuickJS/C ブリッジ。Raspberry Pi UI パッケージはビルドのみ |
| ALT Linux / openEuler | 実験的：Linux x64 Native コアをゲストで実行、UI は未確認 |
| Astra Linux SE 1.8.7 | 実験的：公式 UBI x64 ユーザー空間（ホストカーネル共有）で Native コアを実行、デスクトップ・独自カーネル未検証 |
| RED OS / ROSA Linux | 未検証 |

実験結果は OS 専用の公開成果物やすべての UI フレームワークの対応を意味しません。[実験プラットフォームの検証記録](doc/guides/platform-support.md#experimental-operating-system-evidence)を参照してください。

## AI コーディングエージェント向け MCP Inspector

**マシンの動作を調べ、最初の差異を見つけ、記録から不具合を再現します。**
開発者向け MCP サーバーは Inspector と型付きリプレイを読み取り専用ツールとして提供します。

- 所有者が許可した対応済みのライブ開発セッションで、状態、遷移、観測の欠落を調べます。別の因果診断データでコマンドやタイマーの因果関係と古い結果を調べます。
- テスターが選択した型付き記録を、登録済みのマシン定義とバージョンに照らして再生・検証します。表示用データが同じでも、コンテキストやエフェクトなどの差異を識別します。
- 信頼されたアプリのテスト用フィクスチャが明示的な正しさの判定基準を提供する場合に、実行可能な回帰テストを取得できます。生成ソースの共有は承認済みの合成フィクスチャに限ります。

ソースのチェックアウトから `./gradlew :weather:debugTools:runOfflineWeatherInspector` を実行し、**Start QA typed recording** を選びます。合成データで検索し、選んだ記録をプレビューしてローカルに保存します。[開発者向けリプレイガイド](verification/developer-replay/README.md) と [MCP の設定・ツール](tooling/actron-mcp/README.md) で、そのファイルを指定する方法やアプリ独自の登録方法を確認できます。

これはチェックアウト専用のオプトイン開発ツールで、公開済みの実行時依存関係ではありません。通常の MCP は読み取り専用です。匿名化された表示記録は実行可能なリプレイではなく、型付きの元データはアプリのデータとして保護してください。

MCP クライアントや SDK なしでも、閉じたサンプル記録を出力して CLI で読めます。

```sh
./gradlew :weather:debugTools:exportWeatherMcpFixture
python3 -S tooling/actron-mcp/cli.py --display-fixture examples/weather/debugTools/build/weather-mcp-fixture/receipt.json trace --after 0 --limit 64
```

出力には通常の Gradle ツールチェーンが必要ですが、読み取りは Python 標準ライブラリだけで行えます。Loading → Success と明示的な観測の欠落を確認できます。閉じた表示記録は読み取り専用で、型付きリプレイの実行や回帰テストのソース生成はできません。型付きリプレイには別の信頼されたアプリホストが必要です。[CLI / MCP ツール](tooling/actron-mcp/README.md)。

別の[保護された操作の検証](verification/inspector-action-transport-fixture/README.md)では、隔離されたデバッグ JVM ランタイムで、所有者が個別に許可した型付き操作と正確な受理・処理結果を検証します。公開済みアプリ操作 API ではなく、BOM にも含まれず、通常のリリースバイナリに通信・操作コードは追加されません。

## 導入

リポジトリに `mavenCentral()` を追加し、[Maven Central](https://central.sonatype.com/artifact/io.github.roman-n1/actron-bom) で公開されている BOM のバージョンを選びます。BOM はバージョン制約を提供するだけで、実行時モジュールやデバッグツールを自動では追加しません。Kotlin、Gradle、AGP のバージョンも設定しません。リリースタグのバージョンカタログと Gradle Wrapper は検証済みの構成であり、最小要件ではありません。異なる構成では [ホスト用検証プロファイル](verification/published-consumer/README.md#host-toolchain-profile) を実行し、実際のリリースアプリもビルド・テストしてください。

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

### Android アプリの release と debug の設定

次の設定は Android アプリモジュール（共有 KMP ライブラリではない）に置き、Inspector は debug のみに限定します。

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

Android 専用なら、同じ依存関係をアプリの `dependencies` に追加します。この README の例は現在のソースに対応しています。隣のディレクトリに Actron をチェックアウトしてある場合は、アプリの `settings.gradle.kts` に `includeBuild("../actron")` を追加すると、そのコードを使えます。[対応プラットフォームと CI の検証範囲](doc/guides/platform-support.md)も参照してください。

Android のリリースでは必要な実行時モジュールだけを `implementation` に追加します。Inspector は Android アプリモジュール（`:app` または `:androidApp`）の `debugImplementation` と `src/debug` に限定し、`actron-test` はテスト用ソースセットに配置します。`commonMain`、共有 KMP ライブラリの `androidMain` やリリースにデバッグツールを含めないでください。[BOM と release/debug の設定例](README.md#installation)および[物理的なリリース分離](doc/guides/release-boundary.md)を参照してください。

## カウンターを作る

カウンターでは状態の種類は一つで、値だけが変わります。`on` で受け付けるアクションを宣言し、`target` で次の状態全体を返します。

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

通常の画面は `MachineStore { ... }` で直接宣言できます。定義の再利用、純粋な決定のテスト、記録が必要な場合は、同じルールを `screenMachine` で定義し、`MachineStore(machine = counterMachine, context = CounterState(), scope = scope)` で Store を作ります。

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

Store は所有者の生存期間中に一度だけ作成します。`store.dispatch(CounterAction.Increment)` はアクションをキューに入れ、遅延起動の Store を起動します。戻り値を受け取った時点では、まだ状態が更新されていないことがあります。`store.state` を購読し、所有者を破棄するときに Store を閉じます。`Nothing` は単発のイベントを発行しないことを表します。

Compose では `actron.compose.collectAsUiState` と `androidx.compose.runtime.getValue` をインポートし、`val snapshot by store.state.collectAsUiState()` でメインスレッドから状態を購読します。`Dispatchers.Main` が必要です。入力はマシンごとに順番に処理されますが、スレッドプールを使う場合は処理ごとにスレッドが変わることがあります。[実行とライフサイクル](doc/guides/machine-mvi.md)

## 入力が止まるのを待ち、前の検索をキャンセルする

[Weather の都市検索](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt)では、タイマーを状態に紐づけています。入力が途切れてから 350 ミリ秒後に検索を開始します。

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

次の文字を入力すると `Debouncing` を抜けるので、タイマーもキャンセルされます。先にタイマーが満了した場合、Store は `Loading` への遷移を確定してから `onEnter` を実行します。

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

[requestAction](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/core/mvi/RequestAction.kt) はキャンセルを伝播し、リクエストの失敗をアクションに変換します。`Loading` を抜けると検索はキャンセルされ、すでに終了した状態の処理から届いた結果は Store が無視します。復元時には、未完了の処理が保存済みの状態から再開されます。

古い結果が現在のハンドラーまで届いた場合も、`revision` を照合すれば、どの検索に対する結果か判断できます。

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

`guard` と `target` は同期的に実行します。遷移元の型が決まっているため、キャストせずに `query` を参照できます。遷移先は `target` の戻り値の型から決まります。ノードに明示的な ID を付ければ、クラス名を変えても同じノードを識別できます。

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

単発のイベントには `store.event` を使います。画面を作り直した後も処理すべきエフェクトは、保持を有効にして[処理後に完了を通知](actron-compose/pending-effects.md#collect-and-acknowledge)します。[既存アプリへの導入手順](doc/guides/integrating-actron.md)

## コンポーネントの再生成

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

[Decompose](actron-decompose/README.md) の InstanceKeeper が Store とエントリー処理のコルーチンスコープを保持します。コンポーネントを作り直しても両者は再利用され、InstanceKeeper の破棄時に終了します。エントリー処理が古いコンポーネントやそのライフサイクルに紐づくスコープを参照し続けないようにしてください。

## 一つの画面に何台のステートマシンが必要か

- 検索語や件数はフィールドに持たせます。受け付ける操作や処理の生存期間が変わるところで状態を分けます。
- ログアウト時に接続とチャットをまとめて終了するなら、[階層と履歴](actron-statechart/README.md#typed-hierarchy-history-and-completion)が使えます。
- 接続状態とアップロードの進捗を独立に更新し、一つのスナップショットに収めるなら[並列リージョン](actron-statechart/README.md#typed-parallel-regions)が適しています。
- [天気画面](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/app/assembly/WeatherMachines.kt)では画面と三つのカードを `MachineGroup` でつなぎます。ルートが更新イベントを各カードのアクションに変換します。キューはマシンごとに独立しており、複数のマシンの更新はアトミックではありません。親子を一つのスナップショットで一括更新するなら[子マシンの呼び出し](actron-statechart/README.md#state-local-typed-invocation)を使います。

## 遷移を決めてから I/O を実行する

`Machine.decide` はスナップショットと入力を受け取り、コマンド、タイマーの変更、エフェクトを含む決定を返します。次の例は Store やコルーチンを起動せずに実行できます。

```kotlin
val started = counterMachine.decide(
    counterMachine.initialSnapshot(CounterState()), MachineInput.Start(MachineTime.Zero),
)
val incremented = counterMachine.decide(
    started.snapshot, MachineInput.Dispatch(CounterAction.Increment, MachineTime.Zero),
)
// incremented.snapshot.context.count == 1; no Store or I/O was started.
```

`MachineStore` はエントリー処理を実行し、その結果をキューに戻します。再生時は記録済みの結果を使うので、通信は発生しません。定義とコーデックの互換性を保ち、時刻や乱数はルールの外から渡してください。図に矢印があっても、実行時にその遷移に到達できるとは限りません。

## Weather で不具合が起きた時点に戻る

```sh
./gradlew :weather:desktopApp:run
```

[サンプルアプリ](examples/weather/README.md)の Settings で **Debug panel** を有効にし、**Rome, Italy** を検索します。タイムラインで Found を選ぶと、右側にアクションの内容と遷移前後の状態が表示されます。

![Loading から Success への遷移](doc/assets/weather-inspector-event.png)

**Graph** では現在の状態、タイマー、遷移のカバレッジを確認できます。

![都市検索の状態遷移図](doc/assets/weather-inspector-graph.png)

![履歴をたどり、選んだ地点から実行を再開](doc/assets/weather-time-travel.gif)

**Live** で実行中のアプリに戻ります。**Export** で書き出した記録は **Import** で読み取り専用で開けます。実行中の履歴で **Continue from here** を選ぶと、ステートマシンと Decompose のナビゲーションが一緒に復元されます。[記録と再生の詳細](examples/weather/README.md#session-history-and-replay)

## モジュール

| モジュール | 用途 |
|---|---|
| [actron-bom](build-logic/README.md#version-alignment-bom) | バージョン制約のみ、実行時・デバッグモジュールを追加しない |
| [actron-decompose](actron-decompose/README.md) | ライフサイクル管理とセッションの復元 |
| [actron-compose](actron-compose/README.md) | Compose での状態表示、イベントと保留中のエフェクト |
| [actron-test](actron-test/README.md) | テスト用のヘルパーとトレースの出力（テスト専用） |
| [actron-statechart](actron-statechart/README.md) | ステートマシン DSL、Store、検証、図とログ |
| [actron-diagnostics-sdk](actron-diagnostics-sdk/README.md) | JVM と Android 用の OpenTelemetry・Sentry アダプター |
| [actron-diagnostics-crashlytics](actron-diagnostics-crashlytics/README.md) | Android 用の Crashlytics アダプター |
| [actron-persistence](actron-persistence/README.md) | チェックポイントのエンコード・デコードと復元 |
| [actron-timetravel](actron-timetravel/README.md) | 記録、再生、チェックポイント、独立した分岐 |
| [actron-timetravel-compose](actron-timetravel-compose/README.md) | インスペクター UI とグループの再生操作 |
| [weather](examples/weather/README.md) | 実際の API を使う Compose Multiplatform のサンプルアプリ |

## プロジェクトと開発への参加

Actron は [Koma](https://github.com/koma-kt/koma) からフォークし、独立して開発しています。Maven のグループは `io.github.roman-n1`、Kotlin のパッケージは `actron.*` です。ドメインの値と API は非 null とし、値がない場合は状態や結果の型で表現します。[null の扱い](doc/guides/absence-policy.md)

[コーディング規約](doc/guides/code-style.md)、[開発手順](AGENTS.md)、[AI エージェント向けのガイド](skills/README.md)を参照してください。変更は `./gradlew jvmTest apiCheck checkDebugGraph` で検証できます。[関連資料一覧](README.md#contributing-and-deeper-reading)
