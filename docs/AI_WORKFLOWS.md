# AI Workflows Log - Exercise 5

This file records how we used an AI assistant in Stations 4 and 5. It has the prompts we used, what the AI answered, and how we checked every suggestion with JUnit 5 and MySQL before accepting it.

---

## AI Workflow #1 - AI as Concurrency Code Reviewer (Station 4, Option A)

### Input given to the AI
We gave the AI the vulnerable `reserveSpot(...)` method from `parking-server/.../JdbcParkingSpotRepository.java`, as it was before TODO 4:

```java
Optional<ParkingSpotDTO> current = findById(spotId);                    // (1) CHECK
if (current.isEmpty() || !"AVAILABLE".equals(current.get().status())) {
    return Optional.empty();
}
Thread.sleep(40);                                                         // business latency
String unsafeSql = "UPDATE parking_spots SET status = 'RESERVED', reserved_by = ?, version = version + 1 "
                 + "WHERE spot_id = ?";                                   // (2) ACT - no condition!
```

### Prompt
> "Review this Java JDBC method under 10 concurrent threads hitting MySQL InnoDB simultaneously. Identify the exact concurrency bug (Check-Then-Act / Lost Update) and rewrite reserveSpot using a single atomic Optimistic Locking UPDATE with a version column."

### AI diagnosis (summary of the response)
1. **Bug class: Check-Then-Act race leading to a Lost Update.** The check (`SELECT` through `findById`) and the action (`UPDATE`) run as two separate statements on two separate JDBC connections, each in auto-commit mode. Nothing holds a lock or transaction between them.
2. **Interleaving under 10 threads.** Every server worker thread (one `ConnectionToClient` thread per client, which is deliberately *not* synchronized) runs the `SELECT` inside the same ~40 ms window. All 10 threads see `status = 'AVAILABLE'`, so all 10 pass the guard.
3. **The UPDATE has no guard.** `WHERE spot_id = ?` matches the row every time, so each `executeUpdate()` returns `1`. Each thread overwrites the previous winner's `reserved_by` (Lost Update) and bumps `version` again. Result: 10 clients get `ResponseStatus.OK`, and `version` ends at **11** instead of **2**.
4. **Why `synchronized` in Java is not the right fix.** A JVM lock does not protect against a second server instance, against other applications writing to the DB, or against DB-level interleavings. The database must enforce the invariant itself.
5. **Fix: one atomic conditional UPDATE (Optimistic Locking).** Put the check *inside* the write, so condition and state change run as one atomic statement:
   ```sql
   UPDATE parking_spots
   SET status = 'RESERVED', reserved_by = ?, version = version + 1
   WHERE spot_id = ? AND status = 'AVAILABLE' AND version = ?
   ```
   InnoDB takes an exclusive row lock on the primary-key entry `spot_id = 'A-01'` (a single row, not the whole table). The first thread updates the row (`version` 1 -> 2) and commits. The other 9 threads wait on that row lock, then re-evaluate the `WHERE` against the committed row (`version = 2`, `status = 'RESERVED'`). They match **0 rows**, so `executeUpdate()` returns 0, the repository returns `Optional.empty()`, and the handler returns `ResponseStatus.CONFLICT`.
6. **Bonus: removing the pre-`SELECT`.** This also saves a DB round trip, and it removes the artificial `Thread.sleep(40)` window entirely.

### Rewritten method (applied as TODO 4)
```java
String optimisticSql = "UPDATE parking_spots "
        + "SET status = 'RESERVED', reserved_by = ?, version = version + 1 "
        + "WHERE spot_id = ? AND status = 'AVAILABLE' AND version = ?";
try (Connection conn = getConnection();
     PreparedStatement ps = conn.prepareStatement(optimisticSql)) {
    ps.setString(1, studentId);
    ps.setString(2, spotId);
    ps.setInt(3, expectedVersion);
    int updated = ps.executeUpdate();
    if (updated == 1) {
        return findById(spotId);
    }
}
return Optional.empty();
```

### Empirical verification (we did not trust the AI blindly)
| | Before TODO 4 (Check-Then-Act) | After TODO 4 (Optimistic Locking) |
|---|---|---|
| `test04_optimisticLockingPreventsRaceCondition` | **FAILED**: `RACE CONDITION DETECTED! Expected exactly 1 winner, but 10 clients succeeded!` | **PASSED**: 1 OK, 9 CONFLICT, 0 errors |
| `A-01` row in MySQL after the test | `RESERVED` by `STUDENT-8`, **version = 11** (9 lost updates) | `RESERVED` by the single winner, **version = 2** |

We ran the stress test several times in a row after the fix. It passed on every run (see the Part A and Part B screenshots in the submission document).

---

## AI Workflow #2 - Negative & Authorization Test Generation (Station 5, Option C)

### Input given to the AI
`ParkingServerIntegrationTest.java` (tests 01-04, used as a style reference) and `ReleaseSpotRequest.java`.

### Prompt
> "Write a @Test @Order(5) JUnit 5 method named test05_unauthorizedStudentCannotReleaseOthersSpot for ParkingServerIntegrationTest. Connect two EnhancedClient instances: student S-1001 reserves spot A-01 (version 1) expecting ResponseStatus.OK, then student S-2002 attempts to release A-01 expecting ResponseStatus.NOT_FOUND. Finally assert via repository.findById("A-01") that status remains RESERVED by S-1001."

### What the AI generated
A test that follows the suite's existing conventions (`TEST_PORT`, `sendRequestSync(..., 5)`, `try/finally` disconnect):
1. `owner` (S-1001) reserves `A-01` with version 1 and gets `OK`, `reservedBy = S-1001`, `version = 2`.
2. `intruder` (S-2002) sends `RELEASE_SPOT(A-01, S-2002)` and gets `NOT_FOUND`. The SQL `... AND reserved_by = ?` matches 0 rows.
3. `repository.findById("A-01")` shows the row is still `RESERVED` by `S-1001`.

### Our refinements (human review of the AI output)
- We added `assertEquals(2, version)` after the attack. A rejected release must not bump the optimistic-lock version, because a silent version bump would make the owner's next versioned request fail.
- We added `assertNotNull(errorMessage)`, so the rejection explains why it failed.
- We added a positive control at the end: the rightful owner can still release the spot (`OK` -> `AVAILABLE`). This proves the server blocks only the unauthorized student, not every release.

### Empirical verification
- The full suite passes: `ParkingServerIntegrationTest` **5/5**, `ParkingClientServiceTest` 1/1, `OcsfPlusFrameworkTest` 1/1.
- **Mutation check (proving the test can fail):** we temporarily weakened `releaseSpot` to `... AND (reserved_by = ? OR 1=1)`, which means anyone can release anyone's spot. test05 then **failed** with `Unauthorized release must be rejected with NOT_FOUND ==> expected: <NOT_FOUND> but was: <OK>`. After we restored the real code, it passed again. So the AI-generated test really guards the authorization rule. It is not a test that passes no matter what.
