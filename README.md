# Project Niro

Project Niro is an independent, clean-room Android AI workspace built with Jetpack Compose and Material 3 (`minSdk 26`, `targetSdk 36`), licensed under [Apache-2.0](LICENSE).

## Highlights

- **Multi-provider BYOK streaming:** Supports OpenAI Chat Completions, OpenAI Responses API, Anthropic Messages, Google Gemini, and custom OpenAI-compatible endpoints.
- **Adaptive Material 3 UI:** Responsive layouts across phones, foldables, and wide tablet screens, including Theme Studio presets, custom palettes, light/dark modes, and AMOLED dark styling.
- **Encrypted credential storage:** API keys, MCP authorization headers, Web UI credentials, and SSH host/key secrets are stored via Android Keystore AES-256-GCM or PBKDF2 hashing with no plaintext fallback.
- **Sandboxed tools & MCP:** Built-in workspace file tools, SAF document tree access, PDF/DOCX/XLSX/CSV/ZIP readers, QuickJS (`execute_code`) sandboxing, and a JSON-RPC 2.0 HTTP/SSE MCP client.
- **Opt-in local & remote extensions:** Local GGUF runtime support, pinned SSH hosts, and LAN Web UI stay disabled by default until explicitly enabled in Settings.

## Project Structure

| Module | Purpose |
| :--- | :--- |
| `app/` | Jetpack Compose UI, adaptive shell, `MainActivity`, Keystore storage, scheduling, LAN Web UI, and local model management |
| `core/model/` | Core domain models (`Conversation`, `Message`, `Run`, `RunState`, `Citation`) |
| `core/contracts/` | Provider, streaming event, error, and tool contracts |
| `core/presentation/` | Run lifecycle engine (`GenerationEngine`), submission ledger, and UI state projections |
| `core/tools/` | Tool registry, deny-first authorization, tool-round driver, and budget enforcement |
| `data/database/` | Room database (`v8`), non-destructive migrations, schema exports, FTS, and DAO refusal rules |
| `provider/cloud/` | Streaming SSE parser and cloud provider adapters |
| `provider/local/` | Opt-in local GGUF parser/SAF importer lifecycle and host-key pinned SSH transport |
| `tool/builtin/` | Sandboxed file/edit/snapshot tools, document parsers, web fetch, OCR, QuickJS, and subagent delegation |
| `tool/mcp/` | JSON-RPC 2.0 HTTP/SSE MCP client and registry bridge |

## Build & Test

Configure `JAVA_HOME` (JDK 11+) and `ANDROID_HOME`, then run:

```bash
# Assemble debug APK and run JVM unit tests
./gradlew :app:assembleDebug test

# Assemble release APKs (universal, arm64-v8a, armeabi-v7a)
./gradlew :app:assembleRelease
```

### Release Signing (Optional)

If no release keystore is configured, `:app:assembleRelease` falls back to the local Android debug keystore for smoke testing. To sign with your own release keystore, set these Gradle properties or environment variables:

- Gradle properties: `niro.keystore.file`, `niro.keystore.alias`, `niro.keystore.storePassword`, `niro.keystore.keyPassword`
- Environment variables: `NIRO_KEYSTORE_FILE`, `NIRO_KEYSTORE_ALIAS`, `NIRO_KEYSTORE_STORE_PASSWORD`, `NIRO_KEYSTORE_KEY_PASSWORD`

## License

Project Niro is licensed under the [Apache License 2.0](LICENSE). See [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) for behavioural references and runtime dependency notices.
