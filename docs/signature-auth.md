# Signature auth for the debug server

**Status:** implemented in the current tree (unreleased, pre-1.0). Section §10 tracks what landed;
§11 records the answers chosen for the open questions.
**Scope:** debug-only surface of `com.groundspaceteam:curseyoubuild-sdk`.
**Audience:** SDK maintainers, the agent-side tooling authors, and consumers who need to know what
this does and does not protect.

---

## 1. Problem

Before this change the debug server was gated by three things only:

1. `debuggable == true` — enforced in `sdk/.../internal/CybRuntime.kt` (`install()` refuses a release
   build);
2. the loopback bind `127.0.0.1` (`sdk/.../internal/CybHttpServer.kt`);
3. a one-time 6-digit PIN exchanged for a token (`POST /pair`, `sdk/.../internal/CybRouter.kt`,
   `sdk/.../internal/CybTokenStore.kt`).

That keeps the network out, but it does not scale to a team:

- anyone who adds the dependency and launches a debuggable build can pair themselves;
- a shared team device has a single PIN, so a "who am I" answer is impossible;
- there is no way to say "only the machines I provisioned may talk to this build".

The goal is **not** to make the SDK attack-proof against the device owner (that is impossible for a
debug tool that lives inside a debuggable app). The goal is to make the authorised caller list
**explicit, per-key and revocable by rebuilding**, instead of "whoever finds the port first".

## 2. Chosen approach (option B)

A requester holds a **private key**; the build holds only **public keys**.

- The agent (or developer) generates a key pair into `AndroidKeyStore`; the private half is
  non-exportable.
- The host app ships a **whitelist of public keys** (`keyId:base64url(publicKey)` entries).
- `keyId = Base64URL(SHA-256(publicKey)[0..8))` — 8 bytes, 11 chars, *not* a secret. It is safe in
  an APK, in `local.properties`, in the README and in logs.
- Pairing becomes a challenge–response: the server hands out a random nonce, the client signs it with
  its private key, the server verifies the signature against the whitelist and then issues the same
  opaque token the PIN flow issues today.

Adding a team member = add their public key to the whitelist and rebuild. Removing one = delete the
entry and rebuild. Nobody's private key changes, and no key is ever distributed.

### Rejected alternatives

| Option | Why not |
|---|---|
| Shared secret embedded in the APK (`buildConfigField`) | extracted from the APK with `strings`; becomes "anyone with the artifact" |
| One random key per agent, copied between machines | does not survive a store wipe; one lost key means "export the secret", which breaks non-exportability |
| Invite codes + member list on the device (`members.json`) | scales without rebuilds, but adds a second source of truth that a `clear_data`/reinstall destroys, and needs role checks (issue #C) — deferred, not rejected forever |

## 3. Protocol

Three unauthenticated routes; everything else keeps using `Authorization: Bearer <token>` /
`X-Cyb-Token`.

### 3.1 `GET /health`

```http
GET /health HTTP/1.1
```

```json
{
  "ok": true,
  "service": "curseyoubuild",
  "protocol": 1,
  "auth": "signature",
  "keyIds": ["aB3xQ9k1Z8", "Hh7pL2mN4c"],
  "paired": false,
  "port": 8765,
  "tools": 42
}
```

- `auth` is `"signature"` when the whitelist is non-empty, `"pin"` otherwise.
- `keyIds` lists the whitelist identifiers so a client can tell "my key belongs to this build"
  without trying. It is an identifier, not a secret. Served only when `auth == "signature"`.
- In signature mode the response carries **no app metadata** (`package`, `label`,
  `device_model`, `app_version_*`), because an unauthorised caller must not learn what app is
  running. This is a deliberate break: `CybDiscovery.fromHealth` no longer defaults `package` to
  `""`, so `CybDevice.packageName` / `CybDevice.label` are nullable and `CybTokenStore` keys tokens
  by port when the package is unknown.

### 3.2 `POST /challenge`

```http
POST /challenge HTTP/1.1
Content-Type: application/json

{"keyId": "aB3xQ9k1Z8"}
```

```json
{"ok": true, "nonce": "N2m1…", "expires_in": 60}
```

- `nonce`: 32 random bytes, Base64URL, no padding.
- one-time use, TTL 60 s, at most 8 live nonces; oldest is evicted past the cap.
- unknown `keyId` → `403 UNKNOWN_KEY` (no "which key is valid" hints).
- malformed body → `400 INVALID_ARGS`.

### 3.3 `POST /pair`

```http
POST /pair HTTP/1.1
Content-Type: application/json

{"keyId": "aB3xQ9k1Z8", "nonce": "N2m1…", "signature": "MEUCIQ…"}
```

```json
{"ok": true, "token": "…", "protocol": 1, "package": "com.example.app", "port": 8765}
```

The client signs exactly this byte string (UTF-8):

```
curseyoubuild/v1/pair\n<keyId>\n<nonce>
```

The `curseyoubuild/v1/pair` domain separator is mandatory: it prevents a signature produced here
from being replayed in any other context that may later sign attacker-influenced data.

Server behaviour:

| Situation | Result |
|---|---|
| signature verifies against the whitelisted key for `keyId` | `200` + token (stored in `CybTokenStore`, same as PIN flow) |
| `keyId` not whitelisted | `403 UNKNOWN_KEY` |
| nonce unknown / already used / expired | `403 CHALLENGE_EXPIRED` |
| signature does not verify | `403 BAD_SIGNATURE` |
| body carries `pin` while `auth == "signature"` | `403 DISABLED` |
| more than 10 auth requests per minute | `429`-style refusal (see §6) |

### 3.4 Algorithm

- **ECDSA P-256 with `SHA256withECDSA`, signature in DER encoding.**
- `minSdk` is 26 (`sdk/build.gradle.kts`); `Signature.getInstance("Ed25519")` is only reliably
  available from API 28 (Conscrypt), and pulling BouncyCastle for one algorithm is not worth the
  APK size. ECDSA P-256 exists on every API level we support.
- DER signatures are variable length (typically 70–72 bytes) — never assume a fixed length, never
  slice by offset.
- If a future release wants Ed25519, it is an opt-in negotiated per `keyId` (`pub` prefix says the
  curve), not a silent fallback: a silent fallback is how two halves of a system end up disagreeing.

## 4. Configuration

`CybConfig` (`sdk/src/main/kotlin/com/curseyoubuild/sdk/CybConfig.kt`) gains, **appended with
defaults** so that `CybConfig(8765, true, true, true)` (README, Java sample) still compiles:

```kotlin
data class CybConfig(
    // ... existing parameters unchanged ...
    val publicKeys: Set<String> = emptySet(),   // "keyId:base64url(publicKey)"
    val pairingEnabled: Boolean = true,
)
```

`toString()` is overridden to mask the whitelist (`publicKeys=<2 keys>`); a `data class` `toString`
is otherwise the first place config values leak into `Log.d("$config")`.

Whitelist entries tolerate blank lines, whitespace and `#` comments so they can live in a
`local.properties`-style file.

### 4.1 Two sources, one meaning

`CybInitProvider` (`sdk/src/main/kotlin/com/curseyoubuild/sdk/internal/CybInitProvider.kt`) runs
**before** `Application.onCreate`, so a whitelist passed only to `CybConfig(...)` is too late for the
auto-installed case. Therefore the whitelist can also come from a string resource that the host app
overrides (the SDK ships an empty default in `sdk/src/main/res/values/values.xml`):

```xml
<!-- app/src/debug/res/values/curseyoubuild.xml -->
<resources>
    <string name="cyb_public_keys" translatable="false">
        aB3xQ9k1Z8:MIIB…,Hh7pL2mN4c:MIIB…
    </string>
</resources>
```

`CybRuntime.install()` merges the resource into the effective config once, at install time — that
happens before the provider's auto-install starts the server, so `CybInitProvider` itself stays
unchanged.

Precedence: **`CybConfig.publicKeys` (if non-empty) overrides the resource**. Empty in both places
means PIN mode, i.e. exactly today's behaviour.

Typical host wiring, keeping keys out of VCS code:

```kotlin
// app/build.gradle.kts
val cybKeys: String = (project.findProperty("cybPublicKeys") as String?)
    ?: runCatching { java.util.Properties().apply {
        File(rootDir, "local.properties").inputStream().use(::load)
    } }.getOrNull()?.getProperty("cyb.publicKeys")
    ?: ""
android.defaultConfig.buildConfigField("String", "CYB_PUBLIC_KEYS", "\"$cybKeys\"")
```

Public keys *may* be committed — they are public by definition. Private keys must never leave the
agent's `AndroidKeyStore` and must never appear in any file in this repository.

## 5. Threat model

| Threat | Covered? |
|---|---|
| Another process/app on the device that finds the port and tries to pair | **Yes** — no whitelisted key, `/challenge` refuses |
| A colleague who installs the AAR but has no provisioned key | **Yes** |
| Someone extracts the APK and looks for the secret | **Yes** — only public keys and `keyId`s are in there |
| The same key copied to a second machine | **Yes** — the private key is non-exportable in `AndroidKeyStore` |
| A stale/leaked *token* | Covered by the existing token revoke (`POST /unpair`) |
| Rooted device / Frida hook on the verification path | **No** |
| Someone rebuilds the APK with their own whitelist | **No** — and it is their build, not yours; the separate "signature whitelist of the APK certificate" idea (L1) is what addresses a repackaged APK, it is orthogonal to this feature |
| Removal of a departing developer | **Partial** — remove the key and rebuild; old APKs keep accepting it |
| Compromise of the agent's key store | **No** — the store is then the single point of failure; use `setUserAuthenticationRequired(false)` only on devices you control |

Also note: `/health` in signature mode deliberately exposes less, not more. `keyIds` is disclosed on
purpose (discovery needs it) and it says nothing about the private keys.

## 6. Cross-cutting requirements

- **Fail-closed**: any crypto/parse error denies the request; no exception text is echoed back.
- **No secrets in logs**: `Log`, the in-app log ring buffer (`CrashRecorder`, `LogRingBuffer`), the
  crash handler and the config `toString` must never see a private key, a signature or a full nonce
  line. `CybRuntime` logs the chosen mode only.
- **Rate limiting**: at most 10 auth-path requests per minute (`/challenge` + `/pair` together),
  answered as `429 RATE_LIMITED`. Without it the challenge route is a free CPU/allocation sink.
- **Concurrency**: `CybHttpServer` serves four worker threads — the nonce store and the whitelist
  must be thread-safe.
- **Body limits**: `MAX_BODY_BYTES` applies to `/challenge` and `/pair` like any other route.
- **No new dependencies**: `java.security` only.

## 7. Components

| Module | File | Change |
|---|---|---|
| `protocol` | `CybProtocol.kt` | `PATH_CHALLENGE`; `NONCE_BYTES = 32`, `CHALLENGE_TTL_MS = 60_000`, `CHALLENGE_MAX_LIVE = 8`, `KEY_ID_BYTES = 8`, `PAIR_SIGNING_DOMAIN`; `keyIdOf(publicKey)`; error codes `UNKNOWN_KEY`, `CHALLENGE_EXPIRED`, `BAD_SIGNATURE`, `RATE_LIMITED` |
| `protocol` | `ToolCatalog.kt` | read-only `auth.whoami` → `{keyId, authMode, paired}`, so an agent can tell whose key it used |
| `sdk` | `internal/KeyAllowList.kt` *(new)* | parse `keyId:pub`, `lookup(keyId)`, masked `toString` |
| `sdk` | `internal/NonceStore.kt` *(new)* | `issue()`, `consume(nonce, keyId)`, TTL, cap, thread-safe |
| `sdk` | `internal/SignatureVerifier.kt` *(new)* | `supported()`, `verify(pub, message, signature)`, fail-closed |
| `sdk` | `CybConfig.kt` | `publicKeys`, `pairingEnabled`, masked `toString` |
| `sdk` | `internal/CybRouter.kt` | `/challenge`, signature branch of `/pair`, reduced `/health`, rate limit |
| `sdk` | `res/values/values.xml` | empty `cyb_public_keys` default the host app overrides |
| `sdk` | `internal/CybRuntime.kt` | merge `cyb_public_keys` into the config, pick the mode, log it without secrets |
| `sdk` | `CybPairingActivity.kt` | signature mode hides the PIN and lists the provisioned key ids instead |
| `client` | `CybClient.kt` | `pairWithKey(privateKey, keyId)`; `pair(pin)` → `DISABLED` in signature mode |
| `client` | `CybDiscovery.kt`, `CybDevice.kt` | nullable `packageName`/`label` |
| agent (outside this repo) | `cyb.keygen`, `cyb.prove` | generate the pair in `AndroidKeyStore`; sign a nonce; never export the key |

Existing error codes `UNAUTHORIZED`, `FORBIDDEN`, `DISABLED`, `INVALID_ARGS` are reused;
`CybRouter.statusFor` maps the three new crypto codes (`UNKNOWN_KEY`, `CHALLENGE_EXPIRED`,
`BAD_SIGNATURE`) to `403` and `RATE_LIMITED` to `429`.

Implementation notes worth keeping in mind when editing this code:

- Nonces are bound to the `keyId` that requested them (`consume(nonce, keyId)`), so a nonce issued
  for key A cannot be redeemed with key B.
- A nonce is consumed *before* the signature is checked, so a failed attempt cannot be retried
  against the same challenge.
- The `cyb_public_keys` resource is read through `R.string`, and Android collapses whitespace in
  string resources; `KeyAllowList.split` therefore splits on `,`, `;`, spaces and newlines, and
  strips `#` comments line by line.
- `pairingEnabled = false` with an empty whitelist keeps PIN pairing and logs a warning (Q5) — it
  never locks every caller out.

## 8. Agent workflow

The agent-side recipe lives in `.cursor/rules/cyb-install.mdc` (shipped with the agent tooling, not
with the SDK):

1. `debugImplementation` the SDK.
2. `cyb.keygen` → private key in `AndroidKeyStore`, returns `keyId` and `keyId:pub`.
3. Append the entry to the whitelist (`local.properties` → `CybConfig.publicKeys`, or the
   `cyb_public_keys` resource) — show the diff before writing.
4. Verify `GET /health` reports `auth: "signature"` and lists your `keyId`.
5. `pairWithKey(...)` → token → `auth.whoami` should answer with your `keyId`.
6. Never commit a private key; never print it.

## 9. Test plan

Unit (no Android runtime) — all four suites are in the tree and green:

- `SignatureVerifierTest` — valid vector, tampered message, wrong key, malformed DER, unsupported
  device → `false`.
- `NonceStoreTest` — single use, expiry, cap eviction, concurrent `consume` yields exactly one hit.
- `KeyAllowListTest` — parsing with comments/spaces, garbage entries ignored, lookup miss.
- `CybProtocolTest` — `keyIdOf` vector is stable (the id is part of the wire contract).

Integration (sample app + `curl`) — steps 1–3 of §10 are checked automatically where possible; the
matrix below is the manual pass to run before a release:

| # | Scenario | Expected |
|---|---|---|
| A1 | whitelisted key, valid signature | token issued, `tools/list` / `tools/call` work |
| A2 | `keyId` not whitelisted | `403 UNKNOWN_KEY` |
| A3 | reused / expired nonce | `CHALLENGE_EXPIRED` |
| A4 | wrong key, right `keyId` | `403 BAD_SIGNATURE` |
| A5 | `{"pin": ...}` in signature mode | `403 DISABLED` |
| A6 | empty whitelist | PIN mode, behaviour identical to today |
| A7 | `CybConfig(8765, true, true, true)` | compiles and runs (backward compatibility) |
| A8 | `apktool d` + `strings` on the APK | no private key; only public keys and `keyId`s |
| A9 | `/health` unauthenticated | no `package`/`label`/`device_model`; discovery still finds the device; null `packageName` does not crash |
| A10 | >10 auth requests/minute | refused, server stays healthy |
| A11 | host app logs during signature mode | no key, no signature, no nonce |

Existing suites that must stay green: `protocol/ToolCatalogTest` (gained an `auth.whoami`
read-only assertion), `client/CybClientTest`, `client/CybDiscoveryTest` (updated for nullable
fields).

## 10. Delivery order and review gates

1. ✅ `protocol` constants, `keyIdOf`, error codes, `auth.whoami` + tests.
2. ✅ `sdk` crypto core: `SignatureVerifier`, `NonceStore`, `KeyAllowList` + isolated unit tests.
3. ✅ `sdk` wiring: `CybConfig`, `values.xml`, `CybRouter`, `CybRuntime`, mode-aware
   `CybPairingActivity` (`CybInitProvider` needed no change — the resource is merged at install
   time). The curl matrix A1–A11 still has to be walked on a device by hand — every branch it covers
   also has an automated counterpart (client/server unit tests, see §9), but loopback HTTP on a real
   APK is not exercised by CI yet.
4. ✅ `client`: `pairWithKey`, nullable device model + updated client tests.
5. ✅ Docs: this file, `README.md` (Configuration, Security model, Status). The repo has no
   `CHANGELOG.md`; release notes live in the GitHub release for each tag.
6. ⏳ Agent tooling (`cyb.keygen`, `cyb.prove`, skill) — separate change, outside this repository.

## 11. Open questions

| # | Question | Answer |
|---|---|---|
| Q1 | ECDSA P-256 only, or opt-in Ed25519 later | P-256 only (Ed25519 would be opt-in per `keyId`, never a silent fallback) |
| Q2 | Does signature mode still require `debuggable` | Yes, unchanged |
| Q3 | Is `keyIds` disclosed in `/health` before pairing | Yes (needed by discovery); nothing else about the app is |
| Q4 | Which source wins, resource or `CybConfig` | `CybConfig` overrides the resource |
| Q5 | Behaviour when `pairingEnabled = false` and the whitelist is empty | fall back to PIN + `WARN` log, never lock everyone out |
| Q6 | Revocation without a rebuild | out of scope (invite/member-list variant) |

## 12. Non-goals

- Roles and per-tool permissions.
- Invite codes, member lists persisted on the device, revocation without a rebuild.
- Multi-app hosting on one server.
- Protection against root/hook — a debug tool inside a debuggable app cannot provide it.
- The APK-certificate whitelist (L1) and distribution control (private artifact hosting): separate,
  complementary features. Signature auth says *which requester*; L1 says *which build*.
