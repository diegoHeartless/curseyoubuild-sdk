# Curse You Build — Android SDK

[![Build](https://github.com/diegoHeartless/curseyoubuild-sdk/actions/workflows/sdk.yml/badge.svg)](https://github.com/diegoHeartless/curseyoubuild-sdk/actions/workflows/sdk.yml)

A **debug-only** embedded MCP server for Android apps. Add it to a debug build and an AI agent (or
you, with `curl`) can inspect and drive the running app over a loopback HTTP endpoint: read the
view/Compose hierarchy, tap and type, capture screenshots, read logs, crashes, stalls, network
calls, SharedPreferences, SQLite and files — then run verification checks to prove the app is still
healthy.

Nothing is exposed to the network: the server binds `127.0.0.1`, refuses to start when the host APK
is not debuggable, and requires a pairing token for every call except `/health`, `/challenge` and
`/pair`.

| | |
|---|---|
| **Maven** | `com.groundspaceteam:curseyoubuild-sdk` (manual Central deploy — see [Publishing](#publishing-to-maven-central); local `mavenLocal()` in the meantime) |
| **Package** | `com.curseyoubuild.sdk` (host side), `com.curseyoubuild.client` (agent side) |
| **Endpoint** | `http://127.0.0.1:8765` … `8775` (first free port wins) |
| **Protocol** | MCP over Streamable HTTP, version `2025-06-18` (POST-only, no SSE) |
| **minSdk** | 26 (Android 8.0) |

---

## How it works

```mermaid
flowchart LR
    A[AI agent / PromptCode] -->|JSON-RPC over HTTP| B["CybClient<br/>(client module, JVM)"]
    B -->|"127.0.0.1:8765-8775, Bearer token"| C["CybHttpServer<br/>(sdk module, in-app)"]
    C --> D[CybToolDispatcher]
    D --> E[UI / input / logs / crashes<br/>network / prefs / db / files]
    D --> F[CheckRegistry]
    E --> G[Host Android app]
```

The server lives **inside** the app process. That is what makes the SDK useful: it sees the real
activity, the real `View` tree, the real `SharedPreferences` and the real database, with no adb,
no instrumentation runner and no `READ_LOGS` permission (logcat is unreachable for third-party
apps, so the SDK keeps its own ring buffer).

---

## Modules

| Module | Platform | What it is |
|---|---|---|
| `protocol` | JVM | Wire contract: `ToolCatalog` (27 tool specs), `CybProtocol` constants, `CybError` codes, `McpProtocol`, minimal JSON reader/writer, `ToolArgs` validation. |
| `sdk` | Android library | The embedded server: loopback HTTP, routing, auth/pairing, tool implementations, `CybLog` / `CybNetwork` / `CybCheck` facades, auto-install provider, pairing activity. |
| `client` | JVM | Agent-side client: `CybDiscovery` (port scan), `CybClient` (JSON-RPC + REST), `CybTokenStore` (persisted pairing), `CybToolSource` (OpenAI tool bridging). |

`protocol` and `client` are plain Kotlin/JVM — a desktop agent, a Gradle task or a test can drive a
device without touching Android APIs.

---

## Requirements

- **JDK 17** for the build (AGP 8.10 requires it; JDK 11 fails with an unsupported class file
  version error).
- Android **Gradle Plugin 8.10.1**, **Kotlin 2.2.10**, **Gradle 8.11.1** (wrapper included).
- An Android SDK with `compileSdk 36`; put `sdk.dir=...` in `local.properties`.
- Host app `minSdk 26`, `debuggable true` in the build you test.

---

## Install

The artifacts are **not published to any repository yet**, so pick one of the two local routes.

**A. Publish to `mavenLocal()` (recommended once, then any app can consume it):**

```bash
# from the SDK checkout
./gradlew :protocol:publishToMavenLocal :client:publishToMavenLocal :sdk:publishToMavenLocal
```

```kotlin
// app/build.gradle.kts
repositories { mavenLocal() }

dependencies {
    debugImplementation("com.groundspaceteam:curseyoubuild-sdk:0.1.0")
    // agent side, if the agent runs on the same machine/project:
    // implementation("com.groundspaceteam:curseyoubuild-client:0.1.0")
}
```

**B. Composite build against the checkout:**

```kotlin
// settings.gradle.kts
includeBuild("../curseyoubuild-sdk")
```

```kotlin
// app/build.gradle.kts
dependencies {
    debugImplementation("com.groundspaceteam:curseyoubuild-sdk:0.1.0")
}
```

Use `debugImplementation`, not `implementation`: the SDK must never end up in a release APK.

---

## Quick start

### 1. Install the SDK

By default the SDK installs itself **before `Application.onCreate`** through the
`${applicationId}.curseyoubuild-init` content provider. No code is required.

If you prefer explicit control, remove the provider and call `install` yourself:

```xml
<!-- AndroidManifest.xml, inside <application> -->
<provider
    android:name="com.curseyoubuild.sdk.internal.CybInitProvider"
    android:authorities="${applicationId}.curseyoubuild-init"
    tools:node="remove" />
```

```kotlin
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        // Returns false in non-debuggable builds: the SDK is a debug-only tool.
        CurseYouBuild.install(this, CybConfig(port = 8765))
        // CurseYouBuild.endpoint() -> "http://127.0.0.1:8765"
    }
}
```

```java
// Java callers work too — every entry point is @JvmStatic / @JvmOverloads.
CurseYouBuild.install(this, new CybConfig(8765, true, true, true));
```

### 2. Pair

The server will not answer tool calls until the device is paired. Open the pairing screen — it shows
the package name, the port and a 6-digit PIN — then POST the PIN:

```bash
# Bring the pairing screen up on the device
adb shell am start -a com.curseyoubuild.action.PAIR -p com.example.app

# Forward the loopback port to your machine
adb forward tcp:8765 tcp:8765

curl -s http://127.0.0.1:8765/health
# {"ok":true,"service":"curseyoubuild","package":"com.example.app","paired":false,...}

curl -s -X POST http://127.0.0.1:8765/pair \
  -H 'Content-Type: application/json' \
  -d '{"pin":"123456"}'
# {"ok":true,"token":"…","protocol":1,"package":"com.example.app","port":8765}
```

The PIN is valid for **5 minutes** and **5 attempts**, and is consumed on success. The token is a
32-byte random value; `POST /unpair` (authenticated) revokes it.

From your own device you can also drive it in-process:

```kotlin
CurseYouBuild.openPairingScreen(context)   // shows the PIN
val pin = CurseYouBuild.pairingCode()      // or read it programmatically
CurseYouBuild.isPaired()                   // -> true after a successful pair
```

#### Signature pairing (no PIN)

Ship a whitelist of public keys and the build stops accepting PINs entirely: the caller must prove
it holds a private key whose public half is baked into the APK.

```kotlin
CurseYouBuild.install(this, CybConfig(publicKeys = setOf("aB3xQ9k1Z8:MIIB…")))
```

or, without touching code, override the string resource (typically in `src/debug/res/values`):

```xml
<string name="cyb_public_keys" translatable="false">aB3xQ9k1Z8:MIIB…,Hh7pL2mN4c:MIIB…</string>
```

`GET /health` then answers `{"auth":"signature","keyIds":["aB3xQ9k1Z8"],…}` and carries no app
metadata, and pairing is a challenge–response:

```bash
curl -s -X POST http://127.0.0.1:8765/challenge -d '{"keyId":"aB3xQ9k1Z8"}'
# {"ok":true,"nonce":"N2m1…","expires_in":60}

# sign exactly: curseyoubuild/v1/pair\n<keyId>\n<nonce>   with SHA256withECDSA (P-256)
curl -s -X POST http://127.0.0.1:8765/pair \
  -d '{"keyId":"aB3xQ9k1Z8","nonce":"N2m1…","signature":"MEUCIQ…"}'
# {"ok":true,"token":"…","protocol":1,...}
```

From the client the whole dance is one call:

```kotlin
CybClient.pairWithKey(device, privateKeyFromKeyStore, keyId)   // or pass the PublicKey to derive keyId
```

A nonce is single-use, expires after 60 s, and `/challenge` + `/pair` share a budget of 10 requests
per minute. Adding or removing a requester is an edit to the whitelist plus a rebuild — private keys
never leave their `AndroidKeyStore`. Design and threat model:
[docs/signature-auth.md](docs/signature-auth.md).

### 3. Call a tool

```bash
TOKEN=...   # from /pair

curl -s -X POST http://127.0.0.1:8765/tool/ui.tree \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"args":{"max_depth":6,"max_nodes":200}}'
```

Same thing over MCP (what real agents use):

```bash
curl -s -X POST http://127.0.0.1:8765/mcp \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -H 'Accept: application/json, text/event-stream' \
  -d '{"jsonrpc":"2.0","id":1,"method":"initialize","params":{
        "protocolVersion":"2025-06-18",
        "capabilities":{},
        "clientInfo":{"name":"curl","version":"1"}}}'

curl -s -X POST http://127.0.0.1:8765/mcp \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"jsonrpc":"2.0","id":2,"method":"tools/call","params":{
        "name":"checks.run","arguments":{}}}'
```

`GET /mcp` intentionally answers `405` — there is no SSE stream, and MCP clients fall back to POST
when they see it.

---

## Facades

### `CybLog` — logs the agent can read

`android.util.Log` is not readable by third-party apps, so the host writes through `CybLog`. The
calls are no-ops when the SDK is not installed, so they can stay in the code permanently, and they
still forward to logcat.

```kotlin
CybLog.i("Checkout", "cart loaded: ${items.size} items")
CybLog.w("Sync", "retrying upload", throwable)
CybLog.record(CybLog.Level.ERROR, "Payments", "declined: ${code}")
```

Entries land in an in-process ring buffer with a sequence number, which makes `log.query` readable
incrementally (`since_seq`), filterable by level/tag/substring, and clearable (`log.clear`).

### `CybNetwork` — HTTP calls the agent can read

```kotlin
val client = OkHttpClient.Builder()
    .addInterceptor(CybNetwork.okHttpInterceptor() as Interceptor)   // reflection-based, no okhttp dependency
    .build()

// No OkHttp? report manually:
CybNetwork.record(
    method = "POST",
    url = "https://api.example.com/orders",
    statusCode = 503,
    durationMs = 812,
    requestBytes = 412,
    responseBytes = 98,
    error = "retry budget exhausted",
)
```

`CybNetwork.okHttpInterceptor()` returns `null` (and `isOkHttpAvailable()` returns `false`) when
OkHttp is not on the classpath — the `sdk` module has no OkHttp dependency. Failed calls and non-2xx
responses are visible through `network.list` with `only_failures=true`.

### `CybCheck` — verification the agent runs at the end

```kotlin
CybCheck.register("cart_persists", "the cart survives a process restart") { scope ->
    val items = cartRepository.count()
    if (items > 0) CybCheck.pass("$items items restored")
    else CybCheck.fail("cart is empty after restart")
}

CybCheck.register("login_is_fast", "login screen renders in under 300 ms") { scope ->
    CybCheck.assert(scope.mainThreadResponsive(300), "main thread blocked >300 ms on login")
}
```

`CybCheck.Scope` gives a check access to `context`, `screen`, `isForeground`, `crashCount()`,
`stallCount()`, `networkFailureCount()`, `logCount(minLevel)`, `mainThreadResponsive(timeoutMs)` and
`log()`. Checks are listed by `checks.list` and executed by `checks.run`.

Six checks are built in:

| Check | Asserts |
|---|---|
| `no_crashes` | no uncaught exception was recorded since install/reset |
| `no_stalls` | the main-thread watchdog did not flag a freeze |
| `main_thread_responsive` | the main thread answers within the timeout right now |
| `no_error_logs` | the `CybLog` buffer holds no `ERROR` entries |
| `app_foreground` | the app is in the foreground and showing an activity |
| `no_failed_network` | no failed or non-2xx HTTP call was recorded |

---

## Tools

27 tools, grouped by namespace. Arguments are validated server-side; a `selector` matches widgets by
`id`, `text`, `text_contains`, `content_desc`, `tag`, `class`, `clickable`, `enabled` and `index`
(all criteria must match), and the tree/find/screenshot tools work with both `View` hierarchies and
Compose semantics.

| Tool | Required args | What it does |
|---|---|---|
| **App** | | |
| `health` | — | Liveness: protocol generation, auth mode, pairing state, tool count. No token required. |
| `auth.whoami` | — | The authenticated caller: `keyId`, `authMode`, `paired`. |
| `app.info` | — | Package, version name/code, debug flag, SDK level, ABI, process name, pid. |
| `app.state` | — | Resumed activity/screen, fragments, dialogs, main-thread health, recent crashes; optional trimmed tree and log tail. |
| `app.open` | `uri` | Fires `ACTION_VIEW` to jump to a deep link instead of tapping through the UI. |
| `app.restart` | — | Kills and relaunches the process (optional `clear_data`); resets buffers. |
| **UI** | | |
| `ui.tree` | — | Hierarchical snapshot with id, class, text, content description, clickable/enabled, bounds. |
| `ui.find` | `selector` | Locates widgets and returns ids, text, bounds and a tap-able center point. |
| `ui.screenshot` | — | PNG/JPEG capture, downscaled to fit a model context. |
| **Input** | | |
| `input.tap` | `selector` or `x`+`y` | Taps a widget or coordinates; supports long press. |
| `input.type` | `text` | Types into the focused or selected field; optional clear and IME submit. |
| `input.key` | `key` | `back`, `home`, `recents`, `enter`, `tab`, `escape`, `delete`. |
| **Timing** | | |
| `wait.for` | `kind` | Polls until an activity, text, selector, log line or main-thread idleness holds; fails on timeout. |
| **Diagnostics** | | |
| `log.query` | — | Reads the `CybLog` ring buffer; `since_seq`, level, tag, substring, limit. |
| `log.clear` | — | Drops the log buffer. |
| `crash.list` | — | Uncaught exceptions with stack traces, newest first. |
| `stall.list` | — | Main-thread stalls with the blocked thread's stack trace. |
| `network.list` | — | Recorded HTTP calls: method, url, status, duration, sizes, failures. |
| **State inspection** | | |
| `prefs.list` | — | SharedPreferences files and their key/value pairs. |
| `prefs.get` | `name`, `key` | A single preference value. |
| `db.tables` | — | Tables and views of an app database, with their `CREATE` statement. |
| `db.query` | `sql` | Read-only SQL (`SELECT`/`PRAGMA`/`WITH`), single statement, bound args, row limit. |
| `files.list` | — | Files under `files/`, `cache/`, `no_backup/`, `databases/`. |
| `files.read` | `path` | Text or base64 content of a sandbox file, with a byte cap. |
| **Verification** | | |
| `checks.list` | — | Built-in and registered checks with their descriptions. |
| `checks.run` | — | Runs checks (all by default), pass/fail with details. |
| `reset` | — | Clears logs, crashes, stalls and network records so the next scenario starts clean. |

Deliberately **read-only** today: the SDK verifies app state, it is not a query console. `db.query`
rejects writes, multiple statements and comments; file paths are confined to the app sandbox with
canonical-path checks (no absolute paths, no `..`, no symlink escapes).

---

## HTTP surface

| Route | Method | Auth | Purpose |
|---|---|---|---|
| `/health` | `GET` | — | Discovery and pairing state; reduced payload in signature mode. |
| `/challenge` | `POST` | — | Signature mode only: `{"keyId":"…"}` → `{"nonce":"…","expires_in":60}`. |
| `/pair` | `POST` | PIN or signed challenge | `{"pin":"123456"}` → `{"token":…}`, or `{"keyId":…,"nonce":…,"signature":…}`. |
| `/unpair` | `POST` | token | Revokes the token. |
| `/mcp` | `POST` | token | MCP JSON-RPC: `initialize`, `tools/list`, `tools/call`, `ping`. |
| `/tool/<name>` | `POST` | token | REST alias: `{"args":{…}}` (bare object also accepted). |

Authentication accepts `Authorization: Bearer <token>` or `X-Cyb-Token: <token>`. The optional
`X-Cyb-Protocol: 1` header is checked when present and rejected with `protocol_mismatch` on a
version skew.

Errors are stable and machine-readable — the envelope carries `{"error":{"code":…,"message":…,
"data":…}}` with codes such as `not_paired`, `unauthorized`, `invalid_pin`, `pin_expired`,
`unknown_key`, `challenge_expired`, `bad_signature`, `rate_limited`, `disabled`, `unknown_tool`,
`invalid_args`, `forbidden`, `too_large`, `timeout`, `no_activity`, `not_supported`,
`method_not_allowed`, `protocol_mismatch`. Pairing failures are `403`
(`unknown_key`, `challenge_expired`, `bad_signature`, `disabled`), and more than 10 auth requests in
a minute answers `429 rate_limited`. `/challenge` on a PIN build, or `/pair` while
`pairingEnabled = false`, answers `403 disabled`.

---

## Agent-side client

`com.groundspaceteam:curseyoubuild-client` speaks both surfaces and bridges the tools into an
OpenAI-style function-calling loop.

```kotlin
// 1. Find running SDK instances across the loopback port range (one sweep, ~1s).
val devices: List<CybDevice> = CybDiscovery.scanParallel()
val device = devices.firstOrNull() ?: error("no debug build with Curse You Build is running")

// 2. Reuse a stored token, otherwise pair with the PIN from the on-device screen.
//    Tokens live in ~/.curseyoubuild/tokens.properties, keyed by `package:port`
//    (`unknown:port` in signature mode, where the package is not disclosed).
val client: CybClient = CybClient.connectOrPair(device, pin = "123456")

// 2b. Signature builds: pair with the key that is whitelisted in the app instead.
//     val client = CybClient.pairWithKey(device, keystorePrivateKey, "aB3xQ9k1Z8")

// 3. Expose the tools to a model.
val source = CybToolSource(client, prefix = "android_")
val toolsJson: String = CybTools.toOpenAiToolsJson(source.tools())

// 4. Execute a tool call coming back from the model.
val output: String = source.callJson("android_ui.tree", """{"max_depth":6}""")
val result: CybToolResult = source.call("android_checks.run", emptyMap())
val png: ByteArray? = CybTools.firstImage(result)
if (result.isError) println("${result.errorCode}: ${result.content()}")

client.close()
```

Other entry points: `CybClient.connect(device, token)`, `CybClient.connectStored(device)`,
`CybClient.pairWithKey(device, privateKey, keyId)`, `client.ping()`, `client.unpair()`,
`CybTools.offline()` (tool schemas without a connection, for prompt engineering),
`CybTools.render(result)` (text summary of a result), and `CybDiscovery.health(port)` /
`CybDiscovery.probe(port)` for raw probing.

`CybDevice` reports the build's auth mode: `device.signatureMode` (`auth == "signature"`) and
`device.keyIds`. In signature mode `packageName`, `label`, `deviceModel` and `appVersionName` are
`null` — the server deliberately hides them from unauthenticated callers, so decide by port, or pair
and ask `auth.whoami`.

`CybException` exposes `code`, `status`, `data` and `isAuthFailure`, so a caller can re-pair instead
of parsing messages.

---

## Configuration

```kotlin
data class CybConfig(
    val port: Int = 8765,               // preferred port
    val allowPortFallback: Boolean = true, // next free port in 8765..8775 when busy
    val recordStalls: Boolean = true,      // main-thread watchdog
    val installCrashHandler: Boolean = true, // records the crash, then the default handler runs
    val publicKeys: Set<String> = emptySet(), // "keyId:base64url(publicKey)"; non-empty ⇒ signature pairing
    val pairingEnabled: Boolean = true,    // turns pairing off entirely; ignored without a whitelist
)
```

`publicKeys` overrides the `cyb_public_keys` string resource — and the resource is what lets the
auto-install path (`CybInitProvider`) be provisioned without code. `toString()` masks the whitelist:
`<2 keys>`.

The SDK never swallows crashes: the handler records the exception and delegates to the previously
installed `Thread.UncaughtExceptionHandler`.

---

## Limiting who may use the debug server

A PIN alone means "whoever finds the port and can read the screen". A whitelist of public keys
makes the caller list explicit and revocable:

- the agent generates a key pair in `AndroidKeyStore` (private half non-exportable);
- the host app ships only the matching **public** keys in `CybConfig` / the `cyb_public_keys`
  resource — a public key is not a secret, so it can live in the APK and even in VCS;
- pairing is a challenge–response (nonce + ECDSA P-256 signature) instead of a PIN;
- access is granted and revoked by editing the whitelist and rebuilding; no private key is ever
  distributed.

The mode is picked automatically: a non-empty whitelist means `auth: "signature"`, an empty one
keeps today's PIN flow. Details, wire format and the threat model (including what it does *not*
protect against: root, hooks, a repackaged APK) live in
[docs/signature-auth.md](docs/signature-auth.md).

| Need | How |
|---|---|
| Only provisioned machines may pair | Add their public keys to `publicKeys` / `cyb_public_keys` and rebuild. |
| No pairing at all after provisioning | `pairingEnabled = false` with a non-empty whitelist; existing tokens keep working. |
| Tell whose key was used | `auth.whoami` → `{keyId, authMode, paired}`. |
| Rotate a leaked token | `POST /unpair`, or wipe the app's data. |

---

## Security model

- **Debug-only.** `install` returns `false` when the host APK is not `debuggable`; nothing starts.
- **Loopback-only.** The socket binds `127.0.0.1`, so a device on the same Wi-Fi cannot reach it —
  only processes on the device (or an `adb forward` on the developer's machine) can.
- **Token gated.** Only `/health`, `/challenge` and `/pair` are anonymous. The token is 32 random
  bytes, compared in constant time, revocable by `/unpair`.
- **PIN or key gated pairing.** With an empty whitelist: 6 digits, 5-minute TTL, max 5 attempts,
  burned on success. With a whitelist: single-use nonce (60 s, max 8 live) plus an ECDSA P-256
  signature over `curseyoubuild/v1/pair\n<keyId>\n<nonce>`, verified against the build's public
  keys; `/challenge` + `/pair` share a budget of 10 requests per minute.
- **Reduced disclosure.** `/health` in signature mode publishes the key ids (they are identifiers,
  not secrets) and nothing about the host app, so an unauthorised caller cannot tell what is running.
- **Read-only data access.** No write tools; SQL is validated as a single read-only statement; file
  access is confined to the sandbox.
- **No network egress.** The SDK never uploads anything; the payload limit is 1 MiB per request and
  32 MiB per response.

Because the pairing activity is exported (so an agent app can bring it up on the device), anyone
holding an unlocked debug device can pair with it when the build still uses PINs. A whitelist raises
the bar for a *shared* device — the caller must hold a provisioned private key — without pretending
to stop the device owner, root, or a repackaged APK. Nothing is logged about keys beyond the public
`keyId` and the chosen mode.

---

## Build and test

```bash
./gradlew :protocol:test :client:test :sdk:testDebugUnitTest   # unit tests
./gradlew :sdk:assembleRelease :client:assemble :protocol:assemble
./gradlew :sdk:publishToMavenLocal                             # local artifacts
```

On Windows with a default JDK 11 `JAVA_HOME`, point Gradle at a JDK 17 first:

```powershell
$env:JAVA_HOME = 'C:\Users\<you>\.jdks\jbr-17.0.14'
./gradlew :sdk:testDebugUnitTest
```

CI runs the same commands on every push and pull request to `main`
([`sdk.yml`](.github/workflows/sdk.yml)): JDK 17 (temurin), Gradle 8.11.1, unit tests first, then
the assemble tasks.

### Publishing to Maven Central

[`publish-maven-central.yml`](.github/workflows/publish-maven-central.yml) is a **manual** workflow
(Actions → *Publish SDK to Maven Central (Portal)* → *Run workflow*) that stages, signs and deploys
the artifacts to the Sonatype Central Publisher Portal with JReleaser, the same way
`closed-test-sdk` does:

1. bump `version` in [`gradle.properties`](gradle.properties) — a `-SNAPSHOT` version fails the
   workflow immediately, because the `mavenCentral` deployer is `active: RELEASE` and JReleaser would
   otherwise exit without staging, signing or uploading anything;
2. the workflow imports the GPG key, then **signs a throwaway file** to prove that
   `SIGNING_PASSWORD` really unlocks it (see below) before spending time on the build;
3. stage every module — `:protocol` and `:client` first, `:sdk` last (it depends on `protocol`):
   `./gradlew :protocol:publishMavenPublicationToStagingRepository :client:publishMavenPublicationToStagingRepository :sdk:publishReleasePublicationToStagingRepository`;
4. `./gradlew jreleaserDeploy` signs the staged files with the `gpg` CLI
   ([`jreleaser.yml`](jreleaser.yml), `signing.pgp.mode: COMMAND`) and uploads them to the Portal;
5. open `central.sonatype.com` → *Deployments*, wait for validation, press **Publish**.

Coordinates: `com.groundspaceteam:curseyoubuild-protocol`, `com.groundspaceteam:curseyoubuild-client`,
`com.groundspaceteam:curseyoubuild-sdk` (AAR with sources and javadoc jars). The group is the
**verified Central Portal namespace** `com.groundspaceteam` (central.sonatype.com → *Namespaces*);
Kotlin packages stay `com.curseyoubuild.*`, exactly as `closed-test-sdk` publishes
`com.groundspaceteam:closed-test-sdk` from `io.closedtest.*`.

Secrets (Settings → Secrets and variables → Actions):
`MAVEN_CENTRAL_USERNAME` / `MAVEN_CENTRAL_PASSWORD` (Central Portal User Token),
`SIGNING_KEY` (ASCII-armored private key), `SIGNING_PASSWORD` (its passphrase).

`SIGNING_PASSWORD` must match the key's passphrase **byte for byte**: gpg receives it through
`--passphrase-fd 0`, so a wrong value only shows up as `gpg: signing failed: Bad passphrase`. The
workflow's *Verify GPG key and passphrase* step signs a probe file with the exact value first and,
if that fails, retries with CR line endings and trailing whitespace stripped (a secret pasted from a
file often carries them) and hands the working value to JReleaser. If none of the variants work the
job stops before staging and prints the imported key, the secret length and whether it contains CR /
trailing whitespace / non-ASCII characters — never the value itself. Keep the passphrase ASCII: a
Cyrillic or otherwise non-ASCII passphrase can be re-encoded on the way into the secret, which gpg
sees as a different passphrase.

Preparing the GPG key (one-time):

```bash
gpg --full-generate-key                        # RSA 4096, no expiry
gpg --list-secret-keys --keyid-format=long     # take <KEY_ID> from "sec   rsa4096/<KEY_ID> …"
gpg --keyserver keys.openpgp.org --send-keys <KEY_ID>   # Central fetches the public key there

# SIGNING_KEY must carry the public *and* the secret blocks, otherwise `gpg --import` in CI
# answers "No public key" (`--export-secret-keys` alone may ship secret packets only):
{ gpg --armor --export <KEY_ID>; gpg --armor --export-secret-keys <KEY_ID>; } > signing-private.asc
```

Paste the whole `signing-private.asc` into `SIGNING_KEY`, the key passphrase into
`SIGNING_PASSWORD`, and delete the file afterwards. The `dry_run` input runs JReleaser with
`--dryrun`: everything is staged and signed, nothing is uploaded. The POM layout can be overridden
per-machine with `POM_URL`, `POM_DEVELOPER_*`, `POM_SCM_*`
(see [`buildSrc/src/main/kotlin/Publishing.kt`](buildSrc/src/main/kotlin/Publishing.kt)).

---

## Status

Pre-1.0 (`0.1.0`). Working today: the full server, 27 tools, PIN **and** signature pairing, the
three facades, the agent-side client, 120 unit tests (`protocol` 26, `client` 39, `sdk` 55) and CI.
Release tooling: staged, signed (gpg CLI) Maven Central publication through JReleaser, Apache-2.0
([`LICENSE`](LICENSE)). Not wired yet: instrumentation/E2E tests.
