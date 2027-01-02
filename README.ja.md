# Actron

[English](README.md) · [简体中文](README.zh-CN.md) · [繁體中文](README.zh-TW.md) · [日本語](README.ja.md)

![Actron](doc/assets/actron-chaos-to-order.png)

**型付きステートマシンを使った Kotlin Multiplatform 向け MVI ライブラリ。**

[![Maven Central version](https://img.shields.io/maven-central/v/io.github.roman-n1/actron-statechart)](https://central.sonatype.com/artifact/io.github.roman-n1/actron-statechart)

`when` が入れ子になった MVI の Reducer は、すでにステートマシンであることが少なくありません。Actron では Kotlin DSL で遷移を明示し、手書きの Reducer をステートマシンで置き換えます。`MachineStore` が実行し、UI は Action を送って公開された状態を描画します。同じ定義を状態遷移図、シナリオテスト、実行履歴にも利用します。

**[Medium / ProAndroidDev の原文を読む](https://proandroiddev.com/i-just-wanted-to-improve-mvi-i-ended-up-with-a-state-machine-and-a-time-machine-73aa1d514993)**  
I Just Wanted to Improve MVI. I Ended Up with a State Machine and a Time Machine.

<details>
<summary>他の言語の記事</summary>

- [Русский · Хабр](https://habr.com/ru/articles/1120688/)
- [日本語 · Zenn](https://zenn.dev/roman_yarullin/articles/436034ec7193e0) / [Qiita](https://qiita.com/roman_yarullin/items/96567026af8d8cb1361d)
- [繁體中文 · iT 邦幫忙](https://ithelp.ithome.com.tw/articles/10425930)
- [Deutsch · DEV](https://dev.to/roman_yarullin/ich-wollte-nur-meinen-mvi-reducer-in-kotlin-aufraumen-jetzt-habe-ich-eine-zeitmaschine-4lkb)
- [Español · DEV](https://dev.to/roman_yarullin/solo-queria-ordenar-un-poco-mi-reducer-de-mvi-en-kotlin-y-acabe-construyendo-una-maquina-del-tiempo-4nc6)
- [हिन्दी · DEV](https://dev.to/roman_yarullin/main-to-bs-kotlin-men-apnaa-mvi-reducer-thoddaa-sudhaarnaa-caahtaa-thaa-ab-mere-paas-ttaaim-mshiin-hai-21f8)
- [한국어 · Velog](https://velog.io/@roman_yarullin/Kotlin으로-MVI-리듀서-좀-정리하려다-타임머신까지-만들었습니다)
- [Português do Brasil · TabNews](https://www.tabnews.com.br/romanyarullin/fui-so-dar-uma-arrumada-no-reducer-do-mvi-em-kotlin-e-acabei-fazendo-uma-maquina-do-tempo)

</details>

## 実例：都市検索

[Weather](examples/weather/README.md) は Compose Multiplatform のデモアプリです。都市名を入力して少し待つと、検索結果が表示されます。以下は記事に掲載した簡略図です。完全な実装では Retry も `QueryChanged` に戻ります。

![記事に掲載した都市検索の状態遷移図：Idle、QueryChanged、Debouncing、Loading、Success、Error](doc/assets/article-city-search-state-machine.png)

`screenMachine` DSL では `state` が遷移元、`on` が Action の型、`target` が遷移先の状態を表します。以下は debounce タイマー、Repository の呼び出し、成功結果に対する guard の抜粋です。実際の Loading は入力の変更や失敗も扱います。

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

実装全体：[CitySearchMachine.kt](examples/weather/shared/src/commonMain/kotlin/actron/example/weather/feature/cities/presentation/CitySearchMachine.kt)

1. UI が `ChangeQuery` を送り、`QueryChanged` は空白なら `Idle`、そうでなければ `Debouncing` に遷移します。
2. 入力が変わるたびに前のタイマーをキャンセルします。入力が 350 ms 止まると `Loading` に遷移します。
3. `onEnter` が Repository を呼び出し、`dispatch` で `Found` または `Failed` を返します。Store は状態を確定してから entry の処理を開始します。
4. 読み込み中に入力を変えると、前の entry の処理がキャンセルされます。無効になった状態のアクティベーションからの結果は拒否され、現在のハンドラーに古い結果が届いても revision の guard が拒否します。
5. UI は `snapshot.context` から `Success` または `Error` を描画します。別の手書き Reducer や UI 側の debounce は必要ありません。

## Inspector とタイムマシン

Weather の設定で **Debug panel** を有効にします。タイムラインで Action を選ぶと、前後の状態、利用可能な payload、変更されたフィールド、状態遷移図上で実際に通った経路を確認できます。

![Inspector：Found による Loading から Success への遷移](doc/assets/weather-inspector-event.png)

![Inspector：実際に通った遷移のハイライト](doc/assets/weather-inspector-graph.png)

記録されたスナップショットを行き来して、当時の画面を確認できます。履歴を閲覧してもネットワークリクエストやタイマーは再実行されません。記録をエクスポートし、機密情報が含まれていないか確認してからバグ報告に添付してください。共有用の表示記録はインポートして読み取り専用で調査できます。互換性のある型付き記録は信頼できるホストでリプレイ可能です。実行再開には適切なチェックポイントが必要です。[記録とリプレイの契約](examples/weather/README.md#session-history-and-replay)。

![Weather で記録済みスナップショットをたどる](doc/assets/weather-time-travel.gif)

チェックアウトしたソースから Weather を実行：

```sh
./gradlew :weather:desktopApp:run
```

## Actron の主な機能

- **用途に応じたステートマシン。** フラットな状態、階層と履歴、並行リージョン、状態に紐づく子マシン。独立した機能を同じ画面にまとめるには `MachineGroup` を使用します。[Statechart DSL](actron-statechart/README.md)
- **振る舞いのテスト。** 型付きシナリオ、遷移カバレッジ、決定的なリプレイと[有界な有限モデルの監査](actron-test/finite-model-audit.md)。[テストガイド](actron-test/statechart-testing.md)
- **予測可能な非同期処理と null 安全性。** 状態がタイマーと suspend 処理を所有し、Action を順番に処理します。値の不在は明示的なドメイン型で表現します。[実行契約](doc/guides/machine-mvi.md) · [null の扱い](doc/guides/absence-policy.md)
- **既存アーキテクチャを維持。** Compose、Decompose、永続化、診断アダプターは任意。画面遷移、Repository、DI はアプリ側で管理します。[導入ガイド](doc/guides/integrating-actron.md)
- **共有記録のプライバシー。** 任意の型付きプライバシールールで項目のマスキングや一貫した仮名化ができますが、匿名性は保証されません。[記録のプライバシー API](actron-timetravel/README.md#application-defined-privacy-for-shared-display-files)

## AI コーディングエージェント向け MCP Inspector

オプトインのチェックアウト専用開発ツール MCP は、許可されたセッションと互換性のある型付き記録を**読み取り専用**で検査します。最初の差異を特定でき、回帰テストの生成には信頼できるフィクスチャと明示的な正しさの判定基準が必要です。生成したソースの共有は承認済みの合成フィクスチャに限ります。本番依存や汎用的なリモート制御 API ではありません。[MCP と CLI](tooling/actron-mcp/README.md) · [Agent skills](skills/README.md) · [機能一覧](doc/guides/capabilities.md)。

MCP クライアントや SDK なしでも、閉じたサンプル記録を出力して CLI で読めます。

```sh
./gradlew :weather:debugTools:exportWeatherMcpFixture
python3 -S tooling/actron-mcp/cli.py --display-fixture examples/weather/debugTools/build/weather-mcp-fixture/receipt.json trace --after 0 --limit 64
```

出力には通常の Gradle ツールチェーンが必要ですが、読み取りは Python 標準ライブラリだけで行えます。Loading → Success と明示的な観測の欠落を確認できます。閉じた表示記録は読み取り専用で、型付きリプレイの実行や回帰テストのソース生成はできません。型付きリプレイには別の信頼されたアプリホストが必要です。[CLI / MCP ツール](tooling/actron-mcp/README.md)。

## 対応 OS と検証範囲

UI フレームワークに依存しない実行時ライブラリです。Android、iOS、デスクトップ（macOS、Windows、Linux）、JS/Wasm ブラウザー、およびその他のヘッドレスターゲットに対応。Aurora OS、OpenHarmony/HarmonyOS NEXT、KasperskyOS や一部 Linux ディストリビューションの実験的な検証もありますが、OS 専用の公開成果物を意味するわけではありません。[詳細なターゲット一覧](doc/guides/platform-support.md)。

<details>
<summary>対応プラットフォームと検証範囲の全表</summary>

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

</details>

## 導入

Maven Central で公開済みの [Actron BOM](https://central.sonatype.com/artifact/io.github.roman-n1/actron-bom) を選び、必要なモジュールだけを追加します。記事の例は現在のソースに対応しています。Inspector は開発・デバッグ専用とし、リリース成果物から分離します。[リリース分離](doc/guides/release-boundary.md)。

<details>
<summary>Gradle 設定の詳細（KMP、Android、debug/release）</summary>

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

</details>

<details>
<summary>実行できる Kotlin クイックスタートとコンポーネントのライフサイクル</summary>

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

</details>

<details>
<summary>モジュールと開発への参加</summary>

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

[コーディング規約](doc/guides/code-style.md)、[開発手順](AGENTS.md)、[AI エージェント向けのガイド](skills/README.md)を参照してください。変更は `./gradlew jvmTest apiCheck checkDebugGraph` で検証できます。[関連資料一覧](README.md#contributing-and-deeper-reading) · [1.x の API 安定性と互換性（英語）](doc/guides/api-stability.md)

</details>

Actron は [Koma](https://github.com/koma-kt/koma) から独立したフォークです。Hiroyuki Kusu さんと Koma のコントリビューターに感謝します。
