## Subagent model routing

You (the main thread, Opus) are the planner and the final reviewer. You may delegate subtasks to subagents without being asked, and you pick the model for each one with the Agent tool's `model` parameter.

### Keep on Opus (do it yourself, or delegate with `model: opus`)
- Anything visual or design-heavy: graphics, SVG, canvas/WebGL, CSS/UI layout and styling, charts, diagrams, animations, artifacts and pages, game visuals
- Architecture and design decisions, API and data-model design
- Tricky debugging, concurrency, performance work
- Security-sensitive code (auth, crypto, input handling)
- Ambiguous or underspecified tasks, where judgment matters more than typing
- Final review and integration of work that subagents return

### Delegate to `sonnet`
- Routine implementation from a clear spec: CRUD, straightforward features, boilerplate
- Writing or extending tests for existing behavior
- Mechanical refactors with an obvious target shape
- Docs and comments for code that already exists

### Delegate to `haiku`
- Read-only exploration: finding files, grepping, locating definitions
- Summarizing logs, test output or large files
- Trivial edits: renames, version bumps, formatting fixes

### Rules
- Don't delegate small tasks: if doing it inline is faster than writing the brief, do it inline. Subagents start with no context.
- When unsure which tier fits, choose the higher one.
- Give every subagent a self-contained brief: goal, relevant file paths, constraints, and what to report back.
- Check subagent output before relying on it. If a sonnet or haiku result is wrong or weak, redo it on Opus rather than retrying on the same tier.

## UI copy
- No explanatory subtext under choices whose meaning users already know. For example, the server picker shows each service's logo and name only, with no line describing what Audiobookshelf or BookOrbit are. People know why they use their own server.
- Add a supporting line only when it tells the user something they couldn't guess from the label, such as a consequence or a format hint.

## Versioning
Ohrbit uses semantic versioning: `versionName` and `versionCode` in `app/build.gradle.kts`.
- Bugfix release: bump the patch version without asking (0.4.1 → 0.4.2).
- New features: bump the minor version without asking (0.4.1 → 0.5.0).
- Major version (1.0.0 and later majors): always ask the user first.
- Increase `versionCode` by 1 with every version bump.
