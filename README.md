<div align="center">

<img src=".github/assets/banner.svg" alt="base terminal banner" width="100%" />

<br />

<img src="https://img.shields.io/badge/platform-Android_7.0+_(API_24)-0b0b0a?style=flat-square&labelColor=121211&color=ff6b35" alt="Android 7.0+" />
<img src="https://img.shields.io/badge/app_id-com.base.chat-0b0b0a?style=flat-square&labelColor=121211&color=ff6b35" alt="com.base.chat" />
<img src="https://img.shields.io/badge/theme-dark_only_(%230b0b0a)-0b0b0a?style=flat-square&labelColor=121211&color=5a260f" alt="Dark Only" />
<img src="https://img.shields.io/badge/transport-native_OkHttp_SSE-0b0b0a?style=flat-square&labelColor=121211&color=8fd18a" alt="Native OkHttp SSE" />
<img src="https://img.shields.io/badge/backend-none_(local_storage)-0b0b0a?style=flat-square&labelColor=121211&color=e9e7e2" alt="Zero Backend" />

</div>

<br />

> **base** is a razor-sharp, zero-bloat terminal chat client built for OpenAI-compatible APIs — pre-wired for [`https://nixoryabuse.eu.cc/v1`](https://nixoryabuse.eu.cc/v1).
>
> No gradients. No glassmorphism. No distractions. Just `#0b0b0a` pitch-black ink, `#ff6b35` phosphor orange, `IBM Plex Mono`, 1px borders, Braille spinners, and a blinking block cursor — wrapped in a hardened Android WebView with a native streaming HTTP bridge so CORS can't touch you.

<br />

<img src=".github/assets/terminal-demo.svg" alt="base terminal session preview" width="100%" />

---

## `>` Features

- **Native CORS-free streaming (`OkHttp`)** — real-time SSE chunks from `POST {Base URL}/chat/completions` with automatic non-streaming fallback and `AbortSignal` cancellation.
- **Live model switcher** — fetches `GET {Base URL}/models`, supports instant filtering and manual Model ID entry.
- **Tool calling & web search** — built-in `web_search` and `open_url` tools with inline source citations.
- **Remote MCP client** — Streamable HTTP JSON-RPC (`initialize`, `tools/list`, `tools/call`, `Mcp-Session-Id`) with per-call user approval prompts.
- **File attachments** — multi-file picker for images, PDF (`pdf.js`), DOCX (`mammoth`), code, and plain text with zero broad storage permissions.
- **Model-generated file cards** — ` ```file:name.ext ` blocks render as actionable **download / preview / copy** cards; downloads save directly to `Downloads` (or open the system Share sheet on older Android versions).
- **Hardened security** — strict CSP, DOMPurify HTML sanitization, sandboxed `iframe` previews (`sandbox="allow-scripts allow-modals"`), origin-locked `BaseBridge` (`WebMessageListener`), cleartext HTTP restricted strictly to `localhost` / `127.0.0.1`, WebView debugging disabled in release builds, zero key/prompt logging.
- **One-time low-FPS pixel fire intro** — chunky cellular-automaton flame curtain (~10 FPS) revealing the app on first launch.

---

## `>` Slash Commands

| Command | Description |
| :--- | :--- |
| `/new` | Start a new chat session |
| `/model [id]` | Open the model picker or switch directly by ID |
| `/search` | Toggle web search tool calling |
| `/mcp` | Open MCP server configuration |
| `/settings` | Open connection, prompt, and proxy settings |
| `/export` | Export current chat as Markdown |
| `/clear` | Delete the current chat |
| `/stop` | Abort the active generation |

---

## `>` Automated Debug APK Builds

Every push to `main` (or manual `workflow_dispatch`) triggers [`.github/workflows/build-apk.yml`](.github/workflows/build-apk.yml):

1. Verifies Temurin **Java 17+** and sets up **Gradle 9.3.1**.
2. Generates a temporary runner-only `debug.keystore` (never committed, cached, or uploaded).
3. Runs `gradle :app:assembleDebug --stacktrace --no-daemon`.
4. Uploads `app/build/outputs/apk/debug/app-debug.apk` as the `app-debug-apk` Actions artifact.
5. Publishes the `.apk` directly under **GitHub Releases → Assets** with a unique tag (`debug-apk-build-<run>-<attempt>`), marked as `--latest` for easy phone downloads.

---

## `>` Palette

| Token | Hex | Role |
| :--- | :--- | :--- |
| `--bg` | `#0b0b0a` | Primary background, status bar & navigation bar |
| `--bg2` | `#121211` | Surfaces, user prompt bar, code headers |
| `--line` | `#242422` | 1px structural dividers |
| `--fg` | `#e9e7e2` | Primary terminal text |
| `--acc` | `#ff6b35` | Phosphor orange accent, cursor, `BASE` logo |
| `--accd` | `#5a260f` | Pixel shadow & deep ember |
| `--ok` | `#8fd18a` | Tool success & online indicator |

---

## `>` Credits

```text
✻ Built for nixory (nixoryabuse.eu.cc/v1)
⎿ спасибо @Propixy за то что отпустил меня, дипсика v3 flash
```

Built for people who prefer `>` over pretty bubbles.
