# Agent Guidelines

Write **CRISP** code ([Bitfield Consulting — CRISP code](https://bitfieldconsulting.com/posts/crisp-code)):

- **Correct** — Above everything else, the code must actually work and handle edge cases properly. Never sacrifice correctness for brevity or skip verifying tests and runtime behavior.
- **Readable** — Remove everything that makes code hard to understand. Clear names, logical flow, no cramped one-liners or unnecessary helper indirection.
- **Idiomatic** — Follow the conventions of the language and tools (PaperMC 26.3 APIs, idiomatic Kotlin, Gradle Kotlin DSL, native Make file/order-only targets) to minimize cognitive friction.
- **Simple** — Prefer direct, frugal code over premature abstraction or clever tricks. Some repetition is better than an unnecessary abstraction.
- **Performant** — Last in priority after correctness and simplicity, but still exercise mechanical sympathy (avoid wasteful allocations, blocking the server main thread, or sloppy data structures).

## Software Design

Follow *A Philosophy of Software Design* (John Ousterhout):

- **Fight complexity** — Optimize for low cognitive load, minimal change amplification, and zero unknown unknowns; design strategically rather than patching tactically.
- **Deep modules** — Prefer small, simple interfaces backed by substantial functionality; avoid shallow wrappers and pass-through methods.
- **Pull complexity downward** — Hide implementation details inside modules so callers stay simple.
- **Define errors out of existence** — Shape APIs and defaults so edge cases work naturally instead of proliferating error branches.
- **Useful comments only** — Comment intent, invariants, and non-obvious why; never restate what the code already says.

## Repo Conventions

- **Platform:** PaperMC 26.3, Kotlin 2.5 (JVM 25), Gradle Kotlin DSL (`./gradlew build`).
- **Commits:** Prefix every commit message with `vibe:` (e.g. `vibe: Fix recipe reload`).
- **Git author:** `Maciej Krzyżanowski <krzmaciek@gmail.com>`.
- **Workflow:** Commit straight to `main`, one commit per change. No branches, no pull requests. Ask the owner before each commit so they can react.
- **No AI traces:** Never attribute work to an AI. No `Co-Authored-By` or other trailers, no AI mentions or links in commits, code, comments, or docs.
- **Messages (`src/main/resources/messages.yml`):** Concise, natural Polish using MiniMessage with a restrained color palette — no bloated multi-line headers, bullet spam, or rainbow formatting.
- **Minimalistic style:** Keep code, comments, docs, and file count lean. Avoid wall-of-text slop, boilerplate, and unnecessary classes — preserve the minimal flavor of the codebase.
