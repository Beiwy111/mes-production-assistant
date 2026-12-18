# Five reviewed MES defects: correction contract

User authorized repairing all five findings from the 2026-12-18 teammate review, with regression tests and preservation of existing data and the multi-Agent assistant.

1. Effective allocations across urgent/manual/batch planning must never exceed the source order line demand. Recheck within the existing transaction and order locks; cancelled allocations do not consume demand. Ordinary planning and assistant calls must obey the same rule.
2. An unacknowledged report must retain its original fields and request identity across refresh and reduced remaining quantity, including 6/10, 9/10 and 10/10. Do not silently turn an uncertain retry into a new report; a genuinely new report is allowed after the old receipt is acknowledged or definitively rejected.
3. Authorized administrators/managers and affected operators receive the appropriate reschedule/reassignment refresh event. Maintain account isolation and avoid widening notification inbox permissions or unrelated data visibility.
4. Align the replica concurrency test with the actual GTID_SUBSET return convention, and retain concurrent per-request isolation plus healthy/lagging/failure checks. Do not reverse correct production semantics to satisfy a stale test.
5. Historical finished-product lots use proven batch evidence rather than sample totals for already-submitted quota. Preserve typed/OPENED source identity and old data; ambiguous/missing evidence must not silently permit duplicate allocation. Keep repair and closed/released quantities consistent with existing business rules.

All migrations, real data writes, live AI calls and existing-service restarts are excluded from these corrections. Use external build directories, H2/mock/temporary storage and synthetic browser contracts. Existing private files and runtime artifacts must remain intact. Deliver changes into the user's current checkout after verification; do not push the shared remote without a request.
