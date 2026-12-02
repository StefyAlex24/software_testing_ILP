package de.campusshop.dispatch.service;

import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.repository.InMemoryManifestArchive;
import de.campusshop.dispatch.repository.InMemoryShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

/**
 * Checks stored state when deletion fails partway through.
 * Spies keep the real memory storage behaviour except for the injected failure.
 */
class ShipmentQueryServiceTest {

    private InMemoryShipmentRepository shipments;
    private InMemoryManifestArchive archive;
    private ShipmentQueryService service;
    private ShipmentItem item;

    private final String ref = "SHIPMENT";
    private final String key = "manifests/CARRIER/SHIPMENT.json";
    private final byte[] raw = "{}".getBytes(StandardCharsets.UTF_8);

    /** Starts each test with a matching summary and archive. */
    @BeforeEach
    void setUp() {
        shipments = spy(new InMemoryShipmentRepository());
        archive = spy(new InMemoryManifestArchive());

        item = new ShipmentItem(
                ref, "MANIFEST", "CARRIER",
                LocalDate.parse("2026-11-20"),
                Instant.parse("2026-11-20T09:15:00Z"),
                ShipmentState.REGISTERED, 1, new BigDecimal("6.27"), key
        );

        shipments.put(item);
        archive.archive(key, raw);
        service = new ShipmentQueryService(shipments, archive, new ManifestMapper());
    }

    /** Checks that failure on the first deletion leaves both objects present. */
    @Test
    void failedArchiveDeletionLeavesBothStoredObjects() {
        RuntimeException failure = new IllegalStateException("Archive removal failed");
        doThrow(failure).when(archive).remove(key);

        assertThatThrownBy(() -> service.delete(ref)).isSameAs(failure);

        assertThat(archive.fetch(key).orElseThrow()).isEqualTo(raw);
        assertThat(shipments.get(ref)).contains(item);
        verify(shipments, never()).remove(ref);
    }

    /** Records the partial state left when the second deletion fails. */
    @Test
    void failedSummaryDeletionLeavesMetadataWithoutItsArchive() {
        RuntimeException failure = new IllegalStateException("Summary removal failed");
        doThrow(failure).when(shipments).remove(ref);

        assertThatThrownBy(() -> service.delete(ref)).isSameAs(failure);

        // This exposes a limitation. Passing does not mean deletion is atomic.
        assertThat(archive.fetch(key)).isEmpty();
        assertThat(shipments.get(ref)).contains(item);
    }
}