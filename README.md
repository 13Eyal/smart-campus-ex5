# Smart Campus Parking - Exercise 5 Submission

## Team Details
* **Student 1:** Eyal Hirsch
* **Student 2:** Or {{OR_LAST_NAME}}
* **Course:** 61756 - Software Engineering Methods, Braude College of Engineering, Karmiel
* _Student ID numbers appear only in the Moodle submission document, not in this public repository._

## 3-Layer System Architecture
* **Layer 1 (`ocsf.*`) + Layer 2 (`braude-ocsf-plus`):** A standalone, reusable communication framework, left untouched. It provides:
  * `EnhancedServer`: a Command Dispatcher.
  * `ClientSessionManager`: Unicast, Group Push and Broadcast, with automatic cleanup on disconnect.
  * `EnhancedClient`: `CompletableFuture` requests and `onPush` listeners.
  * `MessageEnvelope`: compile-time `Serializable` enforcement.
* **Layer 3 (`parking-common`):** Pure immutable `Serializable` DTO records (`ParkingSpotDTO`, `ReserveSpotRequest`, `ReleaseSpotRequest`) and `MessageType`.
* **Layer 3 (`parking-server` + MySQL 8.0+):** `SmartCampusServer` plus `JdbcParkingSpotRepository`, which implements `ParkingSpotRepository` (Dependency Inversion Principle). Reservations use atomic Optimistic Locking (`WHERE version = ?`).
* **Layer 3 (`parking-client`):** `ParkingClientService` + `ConsoleClientApp`, with zero MySQL dependency.

```
parking-client ──► braude-ocsf-plus ◄── parking-server ──► MySQL (smart_campus_parking)
      │                  ▲                     │
      └──► parking-common ┘◄───────────────────┘
```

## What We Implemented
| TODO | Location | Change |
|---|---|---|
| 1 | `SmartCampusServer.handleReserveSpot` | Calls `repository.reserveSpot(...)` and returns `OK` with the updated spot, or `CONFLICT`. A malformed payload returns `BAD_REQUEST`. |
| 2 | `SmartCampusServer.handleReleaseSpot` | Calls `repository.releaseSpot(...)` and returns `OK`, or `NOT_FOUND` (the spot is not reserved by this student). |
| 3a | both handlers | `getSessionManager().sendToGroup(zone, MessageEnvelope.push(SPOT_UPDATED, updated))` pushes only to subscribers of that zone. |
| 3b | `ParkingClientService.onSpotUpdated` | `client.onPush(SPOT_UPDATED, env -> listener.accept(env.payloadAs(ParkingSpotDTO.class)))` |
| 3c | `ParkingClientService.disconnect` | `client.disconnect()` fails pending futures immediately, and the server removes the client from all groups. |
| 4 | `JdbcParkingSpotRepository.reserveSpot` | Replaces Check-Then-Act with one atomic conditional `UPDATE` (Optimistic Locking). |
| 5 | `ParkingServerIntegrationTest.test05_...` | An AI-generated authorization test, refined by us and verified with a mutation check. |

The git history has one commit per stage (TODO 1-2, TODO 3, TODO 4, TODO 5), so the progression can be reviewed step by step.

## Build & Run Instructions
1. Run `sql/schema.sql` on MySQL 8.0+ (port `3306`) to create `smart_campus_parking.parking_spots` (6 rows).
2. Open `pom.xml` in IntelliJ IDEA Ultimate (BellSoft Liberica Full JDK 25) and reload the Maven modules.
3. If your MySQL root password is not `root`, update `DEFAULT_PASSWORD` in `parking-server/.../DatabaseConfig.java`, or set `DB_PASSWORD`.
4. Run the JUnit 5 suites: `OcsfPlusFrameworkTest`, `ParkingServerIntegrationTest` (`5/5`) and `ParkingClientServiceTest`. From the command line, `mvn clean test` runs all of them.
5. Live demo (`Run -> Run...`): start `1. SmartCampusServer (Port 5555)`, then `2. ConsoleClient - Student 1` and `3. ConsoleClient - Student 2`. Sample session:
   ```
   (both)      sub ZONE_A
   (Student 1) reserve A-01 S101 1     -> Student 2 sees [LIVE PUSH] A-01 RESERVED version=2
   (Student 2) reserve A-01 S202 1     -> REJECTED [CONFLICT] (stale version)
   (Student 2) quit                    -> server: "Client disconnected cleanly"
   (Student 1) red Stop button         -> server: "Client connection lost ... (total connected: 0)"
   ```

## Concurrency & AI Verification Summary
* **Concurrency Fix (`TODO 4`):** We replaced the vulnerable `Check-Then-Act` sequence with a single atomic conditional `UPDATE`: `SET version = version + 1 WHERE spot_id = ? AND status = 'AVAILABLE' AND version = ?`. It relies on InnoDB primary-key row locks. We verified it against 10 concurrent clients in `test04`:
  * **Before:** 10/10 clients got `OK` and `version` reached `11`.
  * **After:** 1 `OK`, 9 `CONFLICT`, and `version = 2`.
* **AI Workflows:** We used AI for a Concurrency Code Review (`TODO 4`) and to generate the negative authorization test `test05_unauthorizedStudentCannotReleaseOthersSpot` (`TODO 5`). Both were verified empirically in JUnit 5. The prompts, AI output, our refinements and the verification evidence are in [`docs/AI_WORKFLOWS.md`](docs/AI_WORKFLOWS.md).

## Verification Checklist
- [x] `OcsfPlusFrameworkTest` (`braude-ocsf-plus`) - PASSED
- [x] `ParkingServerIntegrationTest` (`test01`..`test05`, including AI-generated authorization test) - PASSED (5/5)
- [x] `ParkingClientServiceTest` (`parking-client`, no MySQL) - PASSED
- [x] Live multi-client run: group push, version CONFLICT, clean (`quit`) and abrupt (Stop) disconnect cleanup
- [x] Repository is clean: no `target/` folders committed (see `.gitignore`)
