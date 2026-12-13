---
trigger: always_on
---

# ChatInLove Engineering & Documentation Standards

Follow these project standards for every change in `chat-love-in`:

## 1. Architecture & SOLID Principles (Backend Java)
- **Thin Controllers (SRP)**: REST and WebSocket controllers (`*Controller`) must only handle request/principal validation, HTTP/STOMP mapping, and delegating to services. Never inject repositories into controllers to perform business logic, aggregations, or permission checks directly.
- **Single Responsibility**: Keep services focused. Extract cohesive concerns into dedicated components (e.g., `service/policy/`, `service/socbot/`, `service/export/`, `service/security/`, `service/call/`, `ws/signal/`).
- **Open/Closed & Strategy/Command Patterns**: Prefer interface-driven registries (`List<Strategy>` / `List<Command>` or `EnumMap` rules) over large `switch` or `if/else` chains when handling extensible types (e.g., `SocBotCommand`, `TableExportStrategy`, `ConversationPermissionPolicy`).
- **Dependency Inversion & Backwards Compatibility**: Depend on abstractions for policies and strategies. When adding new dependencies to services instantiated manually in existing tests, preserve backwards-compatible constructors or safe defaults so existing tests never break.
- **No N+1 Queries**: Batch-fetch related entities (`IN (...)` or `JOIN FETCH`) when mapping lists or pages.
- **Backend-Enforced Security**: Always enforce permissions, rate limits, and bot capabilities on the server (HTTP and WebSocket). Never rely on frontend UI hiding alone.

## 2. Database & Migrations
- Never edit an already-applied Flyway migration (`src/main/resources/db/migration/V*.sql`).
- Always create a new sequential migration file `V<next>__<snake_case_description>.sql`.

## 3. Dashboard Frontend Standards (`src/main/resources/static/dashboard/`)
- Keep ES modules small, cohesive, and separated by layer (`core/`, `services/`, `ui/`, `views/`). Split complex views into focused sub-modules (e.g., `views/database/`).
- Use semantic CSS variables from `css/tokens.css` (`--primary`, `--accent`, `--bg-surface`, `--ok-border`, etc.). Never hardcode theme-specific colors in `layout.css` or `components.css`.
- Guard async pagination/filtering against out-of-order responses (`requestId` checks) and preserve scroll/layout stability.

## 4. Mandatory Documentation & README Sync
Every time you add, remove, or modify:
- REST endpoints, WebSocket signals, or request/response DTOs
- Bot API contracts or webhook headers (e.g., `X-Bot-Token`, `X-Bot-Webhook-Secret`)
- Environment variables, startup initializers, or Flyway migrations
- Major architectural modules or developer workflows

You **MUST** update the affected documentation files in the same task:
- `README.md` (project overview, setup, env vars, architecture highlights)
- `API_DOCUMENTATION.md` / `API_SUMMARY.md` (API contracts & schemas)
- `FRONTEND_PROTOCOL.md` / `FRONTEND_IMPLEMENTATION_CHECKLIST.md` (frontend integration contracts)

Never document unverified endpoints, headers, or behaviors—match the exact names in code.

## 5. Verification Before Finishing
- **Java changes**: Run `./mvnw.cmd test-compile -q` (and relevant tests) and ensure exit code `0`.
- **Dashboard JS changes**: Run `node --check` on all modified `.js` files.
