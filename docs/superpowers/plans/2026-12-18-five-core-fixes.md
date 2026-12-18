# Five MES corrections implementation plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [x]`) syntax for tracking.

**Goal:** Correct all five reviewed defects and verify the core workflow and assistant regressions without modifying live data.

**Architecture:** Extend existing transactional planning and quality rules, preserve uncertain report requests, and reuse authenticated realtime scopes. Keep service boundaries and public assistant contracts intact.

**Tech Stack:** Java 17/Spring/MyBatis/JdbcTemplate/H2/JUnit, Vue/ElementPlus/Node tests, Python graph regressions.

**Spec:** `docs/superpowers/specs/2026-12-18-five-core-fixes.md`

## Global Constraints

- Preserve original database, Redis, assistant bindings, local credentials and backend/target.
- All build and verification outputs live outside the original checkout.
- No migrations, existing-service restarts, actual model calls or shared remote pushes.
- Use synthetic data and in-memory/private test infrastructure only.
- Do not delete historical lots, plans or reports to make a regression pass.

## Review Focus

- Urgent planning followed by refreshed ordinary/manual/batch/assistant planning; quantities, cancellation and concurrent order ownership.
- Lost report success response at 6/10, 9/10, 10/10; reload, edited pending fields, retries and account changes.
- Reassignment notification to both operators plus authorized managers, with no unrelated operator exposure.
- Replica query result conventions and concurrent request isolation, including unreachable/lagging fallback.
- Legacy OPENED batch evidence vs sample counts, missing/conflicting receipts, repair exclusions and duplicate inspection requests.

## Task A: Shared planning allocation limits

Files: existing planning/reschedule services, a focused allocation guard if needed, regression tests. Do not edit the quality-owned MesWorkflowService concurrently; report integration points to controller.
- [x] Add failing regression for urgent allocation followed by ordinary/batch allocation.
- [x] Run regression against baseline; retain failing result.
- [x] Add transactional shared remaining-demand checks and consistent order-state handling.
- [x] Verify over-allocation, partial/cancelled allocations and valid remaining allocations.

## Task B: Preserve report retry identity and payload

Files: `frontend/src/utils/workReportRetry.js`, `frontend/src/components/production/OperatorProcessWorkbench.vue`, associated Node/component tests.
- [x] Demonstrate real input-component clamp and request replacement under lost response.
- [x] Keep original pending fields/identity immutable during uncertain retries and expose clear recovery behavior.
- [x] Add 6/10, 9/10, 10/10 reload/component regressions and normal-success/new-report cases.
- [x] Run targeted tests and production build.

## Task C: Complete authorized event refresh scopes

Files: `training/realtime/RealtimeHub.java`, narrowly scoped sender changes if required, websocket regression tests.
- [x] Add failing role/account visibility tests for reschedule and reassignment.
- [x] Cover authorized managers and the replaced operator while retaining targeted privacy.
- [x] Verify actual mocked websocket messages and negative recipient cases.

## Task D: Repair replica-test contract

Files: `training/datasource/ReplicaFenceRaceTest.java`, routing tests if needed.
- [x] Retain baseline full-suite failure evidence and confirm correct GTID_SUBSET semantics.
- [x] Update the mock convention and assert query contract, concurrent isolation and source fallback behavior.
- [x] Run scoped tests then the full backend regression.

## Task E: Historical inspection lot quota

Files: `MesWorkflowService.java`, `QualityTraceEvidence.java` as necessary, `CoreProductionReliabilityTest.java`/focused evidence tests.
- [x] Add failing old batch100/sample5 regression with real H2 quota/submit path.
- [x] Use reliable source evidence for quota and retain repair/closure business rules.
- [x] Add missing/conflicting evidence and ordinary typed-lot tests; no data backfill.
- [x] Run targeted core workflow and quality tests.

## Closing verification

- [x] Review every change against all five findings, including shared-entry planning paths.
- [x] Full backend suite passes apart from clearly recorded conditional live/platform skips.
- [x] Full frontend Node suite and all-feature production build pass.
- [x] Existing Python graph and monitoring/data/tool guard tests pass.
- [x] Fresh independent review; resolve material findings and test affected paths.
- [x] Confirm protected-file hashes unchanged, record evidence and sync verified changes into original checkout.
- [x] Deliver a concise Chinese result and local acceptance report; no remote push.
