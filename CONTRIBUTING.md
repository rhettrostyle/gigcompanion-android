# Contributing to GigCompanion Android

## Standing Rules

- **Changelog rule:** Every commit that introduces a user-facing feature, behavioral change, bug fix, or notable build/schema update must add a concise bullet under `## [Unreleased]` in `CHANGELOG.md` (`Added` / `Changed` / `Fixed`). Skip purely cosmetic refactors, internal doc typos, or private pricing/strategy notes.
- **Play Policy & Read-Only Compliance:** Keep `canPerformGestures="false"`, `isAccessibilityTool` unset, zero `QUERY_ALL_PACKAGES`, and read-only no-gig-app-login compliance intact on all builds.
- **Verification:** Run `.\gradlew.bat testDebugUnitTest` before committing changes.
