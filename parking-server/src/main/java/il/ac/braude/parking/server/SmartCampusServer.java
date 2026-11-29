package il.ac.braude.parking.server;

import il.ac.braude.ocsfplus.protocol.MessageEnvelope;
import il.ac.braude.ocsfplus.server.EnhancedServer;
import il.ac.braude.parking.common.MessageType;
import il.ac.braude.parking.common.ParkingSpotDTO;
import il.ac.braude.parking.common.ReleaseSpotRequest;
import il.ac.braude.parking.common.ReserveSpotRequest;
import ocsf.server.ConnectionToClient;

import java.util.List;
import java.util.Optional;

/**
 * Smart Campus Parking Server built on top of the standalone braude-ocsf-plus framework.
 * Notice: ZERO socket boilerplate, ZERO switch-case monolith, ZERO manual disconnect maps!
 */
public class SmartCampusServer extends EnhancedServer {

    public static final int DEFAULT_PORT = 5555;

    private final ParkingSpotRepository repository;

    public SmartCampusServer(int port, ParkingSpotRepository repository) {
        super(port);
        this.repository = repository;
        registerHandlers();
    }

    private void registerHandlers() {
        // Working reference example (works out-of-the-box!)
        registerHandler(MessageType.SUBSCRIBE_ZONE, this::handleSubscribeZone);

        // TODO 1 & TODO 2: Complete the handler methods below
        registerHandler(MessageType.RESERVE_SPOT, this::handleReserveSpot);
        registerHandler(MessageType.RELEASE_SPOT, this::handleReleaseSpot);
    }

    /**
     * Reference example:
     * 1. Extracts zone name safely from MessageEnvelope.
     * 2. Adds client to the zone group via braude-ocsf-plus ClientSessionManager.
     * 3. Fetches spots from MySQL and wraps them in a Serializable ArrayList.
     */
    private MessageEnvelope handleSubscribeZone(MessageEnvelope request, ConnectionToClient client) throws Exception {
        String zoneName = request.payloadAs(String.class);
        getSessionManager().joinGroup(zoneName, client);
        List<ParkingSpotDTO> spots = repository.findByZone(zoneName);
        return MessageEnvelope.ok(request, MessageEnvelope.serializableList(spots));
    }

    /**
     * TODO 1 (and TODO 3a): Implement RESERVE_SPOT handler.
     * Steps:
     * 1. Extract ReserveSpotRequest using request.payloadAs(ReserveSpotRequest.class).
     * 2. Call repository.reserveSpot(req.spotId(), req.studentId(), req.expectedVersion()).
     * 3. If Optional is empty -> return MessageEnvelope.conflict(request, "Spot already reserved or version mismatch").
     * 4. If present ->
     *    a) (TODO 3a) Push live SPOT_UPDATED to the spot's zone group:
     *       getSessionManager().sendToGroup(updated.zoneName(), MessageEnvelope.push(MessageType.SPOT_UPDATED, updated));
     *    b) Return MessageEnvelope.ok(request, updated).
     */
    private MessageEnvelope handleReserveSpot(MessageEnvelope request, ConnectionToClient client) throws Exception {
        ReserveSpotRequest req = request.payloadAs(ReserveSpotRequest.class);
        if (req == null || req.spotId() == null || req.studentId() == null) {
            return MessageEnvelope.badRequest(request, "RESERVE_SPOT requires spotId, studentId and expectedVersion");
        }

        Optional<ParkingSpotDTO> result =
                repository.reserveSpot(req.spotId(), req.studentId(), req.expectedVersion());
        if (result.isEmpty()) {
            return MessageEnvelope.conflict(request,
                    "Spot " + req.spotId() + " already reserved or version mismatch (expected version "
                            + req.expectedVersion() + ")");
        }

        ParkingSpotDTO updated = result.get();
        // TODO 3a: live push ONLY to clients subscribed to this spot's zone
        getSessionManager().sendToGroup(updated.zoneName(),
                MessageEnvelope.push(MessageType.SPOT_UPDATED, updated));
        return MessageEnvelope.ok(request, updated);
    }

    /**
     * TODO 2 (and TODO 3a): Implement RELEASE_SPOT handler.
     * Steps:
     * 1. Extract ReleaseSpotRequest using request.payloadAs(ReleaseSpotRequest.class).
     * 2. Call repository.releaseSpot(req.spotId(), req.studentId()).
     * 3. If Optional is empty -> return MessageEnvelope.notFound(request, "Spot not reserved by " + req.studentId()).
     * 4. If present ->
     *    a) (TODO 3a) Push live SPOT_UPDATED to the spot's zone group via getSessionManager().sendToGroup(...).
     *    b) Return MessageEnvelope.ok(request, updated).
     */
    private MessageEnvelope handleReleaseSpot(MessageEnvelope request, ConnectionToClient client) throws Exception {
        ReleaseSpotRequest req = request.payloadAs(ReleaseSpotRequest.class);
        if (req == null || req.spotId() == null || req.studentId() == null) {
            return MessageEnvelope.badRequest(request, "RELEASE_SPOT requires spotId and studentId");
        }

        Optional<ParkingSpotDTO> result = repository.releaseSpot(req.spotId(), req.studentId());
        if (result.isEmpty()) {
            return MessageEnvelope.notFound(request,
                    "Spot " + req.spotId() + " is not reserved by " + req.studentId());
        }

        ParkingSpotDTO updated = result.get();
        // TODO 3a: live push ONLY to clients subscribed to this spot's zone
        getSessionManager().sendToGroup(updated.zoneName(),
                MessageEnvelope.push(MessageType.SPOT_UPDATED, updated));
        return MessageEnvelope.ok(request, updated);
    }

    @Override
    protected void serverStarted() {
        System.out.println("[SERVER] SmartCampusServer is listening on port " + getPort());
    }

    @Override
    protected void serverStopped() {
        System.out.println("[SERVER] SmartCampusServer stopped listening.");
    }

    public static void main(String[] args) {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : DEFAULT_PORT;
        ParkingSpotRepository repo = new JdbcParkingSpotRepository();

        try {
            int count = repo.findByZone("ZONE_A").size();
            System.out.println("[DB] Connected to MySQL successfully (ZONE_A spots loaded: " + count + ")");
        } catch (Exception ex) {
            System.err.println("[DB] ERROR: Could not connect to MySQL (" + DatabaseConfig.getUrl() + ")");
            System.err.println("[DB] Check that MySQL is running, sql/schema.sql was executed, and DatabaseConfig password is correct.");
            System.err.println("[DB] Details: " + ex.getMessage());
            return;
        }

        SmartCampusServer server = new SmartCampusServer(port, repo);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                server.close();
            } catch (Exception ignored) {
            }
        }));

        try {
            server.listen();
        } catch (Exception ex) {
            System.err.println("[SERVER] Failed to start on port " + port + ": " + ex.getMessage());
            System.err.println("[SERVER] Tip: If port is already in use, click Stop (Terminate) on any previous server run!");
        }
    }
}
