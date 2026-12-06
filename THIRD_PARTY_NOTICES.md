# Third-party notices

Project Niro is an independent, clean-room Android client. No source code, assets, strings or
screenshots from any other application are included in this repository.

## Behavioural references

The projects below were consulted for *observable behaviour only* (screen structure, interaction
flows, persistence and lifecycle expectations). They are not dependencies, no code was copied from
them, and no file in this repository is a translation of their source.

| Project | Licence | Why it is named |
|---|---|---|
| [ares](https://github.com/areslabs/ares) | MIT | Reference for chat/transcript behaviour and provider configuration flows. |
| [opencode](https://github.com/sst/opencode) | MIT | Reference for agent loop behaviour, tool round semantics and session model. |
| [hermes-agent](https://github.com/NousResearch/hermes-agent) | MIT | Reference for tool-call lifecycle and run state transitions. |
| [hermes-mobile](https://github.com/NousResearch/hermes-mobile) | Apache-2.0 | Reference for mobile chat layout and message rendering behaviour. |

Each named project remains under the copyright and licence of its own authors. Its MIT or
Apache-2.0 licence text is available in that project's repository.

## Agora (GPL-3.0)

Agora was read **for behaviour only**, as the pinned reference build for parity checks. No Agora
code, prompt text, resource, asset, logo, product name or copy was reproduced here, and nothing in
this repository is derived from its GPL-3.0 source. That includes the reference-derived research
notes, which describe observable behaviour rather than implementation. Because no GPL-3.0 code
entered this repository, Project Niro's own licence is unaffected by it.

## Runtime dependencies

The libraries this app actually links against (AndroidX, Compose, Room, Kotlin, kotlinx, OkHttp)
are declared in `gradle/libs.versions.toml`; each ships under its own Apache-2.0, MIT or BSD
licence, and its notice obligations remain with the upstream project.

### quickjs-kt 1.1.0 (Apache-2.0)

`io.github.dokar3:quickjs-kt` provides the QuickJS engine behind the `execute_code` tool. It is
linked but never reachable from a normal turn: the tool is registered only when a script engine is
installed, and every script runs inside the tool sandbox under a wall-clock timeout and a heap
ceiling. Its Kotlin and coroutine transitive versions are higher than this project's, which is why
the dependency is isolated in `:tool:builtin` rather than in the app module.

