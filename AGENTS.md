# AGENTS.md — ChatInLove Project Rules

All AI coding agents working in this repository must follow [`.agents/rules/coding-standards.md`](.agents/rules/coding-standards.md):

1. **SOLID & Design Patterns**: Keep controllers thin, separate responsibilities into focused services (`policy/`, `socbot/`, `export/`, `security/`, `call/`, `signal/`), and use Strategy/Command/EnumMap patterns instead of growing `switch` or `if/else` blocks.
2. **Backwards Compatibility**: Preserve existing test constructors and API contracts unless a breaking change is explicitly requested.
3. **Database**: Add new Flyway migrations (`V<next>__*.sql`) rather than editing existing ones; batch queries to avoid N+1.
4. **Dashboard Frontend**: Keep ES modules modular, use `tokens.css` semantic variables, and handle async race conditions cleanly.
5. **Documentation Sync (Mandatory)**: Whenever code changes affect APIs, WebSocket signals, Bot contracts, env vars, or architecture, update `README.md` and the relevant protocol/API docs (`API_DOCUMENTATION.md`, `API_SUMMARY.md`, `FRONTEND_PROTOCOL.md`, `FRONTEND_IMPLEMENTATION_CHECKLIST.md`) in the same change.
6. **Verify**: Run `./mvnw.cmd test-compile -q` for Java changes and `node --check` for Dashboard JS changes.
