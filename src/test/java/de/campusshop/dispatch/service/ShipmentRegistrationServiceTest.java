package de.campusshop.dispatch.service;

import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.*;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.Rating;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.model.Tariff;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Checks registration using mocked storage and tariff lookups.
 * Covers pricing, duplicate rejection, operation order and failure cleanup.
 */
@ExtendWith(MockitoExtension.class)
class ShipmentRegistrationServiceTest {

    @Mock
    private ShipmentRepository shipments;

    @Mock
    private ManifestArchive archive;

    @Mock
    private TariffClient tariffClient;

    private ShipmentRegistrationService service;

    private final String testManifestNo = "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8";
    private final String testCarrierId =  "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";

    // I fix the clock so registration time has a predictable value.
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:15:00Z"), ZoneOffset.UTC);

    private final byte[] testRawManifest = """
            {
              "manifestNo": "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
              "carrier": {
                "carrierId": "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
                "name": "Campus Couriers",
                "contactEmail": "ops@campus-couriers.example"
              },
              "dispatchDate": "2026-11-20",
              "originWarehouse": "EDI-01",
              "parcels": [
                {"tariffCode": "TRF-1", "weightKg": 2.5},
                {"tariffCode": "TRF-2", "weightKg": 0.8}
              ],
              "carrierInternalNotes": "must be preserved"
            }
            """.getBytes(StandardCharsets.UTF_8);

    /** Supplies the mocks directly, so no Spring context is needed. */
    @BeforeEach
    void setUp() {
        service = new ShipmentRegistrationService(
                shipments, archive, tariffClient,
                new ChargeCalculator(), new ManifestMapper(), clock
        );
    }

    /** Builds the manifest used for the standard pricing examples. */
    private DispatchManifest testManifest() {
        return manifestWith(
                new ParcelDto("TRF-1", new BigDecimal("2.5")),
                new ParcelDto("TRF-2", new BigDecimal("0.8"))
        );
    }

    /** Keeps the carrier and date fixed while changing the parcels. */
    private DispatchManifest manifestWith(ParcelDto... parcels) {
        return new DispatchManifest(
                testManifestNo,
                new CarrierDto(
                        testCarrierId, "Campus Couriers",
                        "ops@campus-couriers.example"
                ),
                LocalDate.parse("2026-11-20"),
                "EDI-01",
                List.of(parcels)
        );
    }

    private Tariff testStandardTariff() {
        return new Tariff(
                "TRF-1", "Standard",
                new BigDecimal("4.50"),
                new BigDecimal("1.20"),
                new BigDecimal("0.10")
        );
    }

    private Tariff testExpressTariff() {
        return new Tariff(
                "TRF-2", "Express",
                new BigDecimal("6.00"),
                new BigDecimal("2.00"),
                new BigDecimal("0.15")
        );
    }

    /** Makes both tariff lookups return predictable pricing data. */
    private void stubKnownTariffs() {
        when(tariffClient.findTariff("TRF-1"))
                .thenReturn(Optional.of(testStandardTariff()));
        when(tariffClient.findTariff("TRF-2"))
                .thenReturn(Optional.of(testExpressTariff()));
    }

    /** Checks registration order, the stored summary and both parcel results. */
    @Test
    void registersArchivesAndIndexesAShipment() {
        when(shipments.manifestExists(testManifestNo)).thenReturn(false);
        stubKnownTariffs();

        ShipmentRecord result = service.register(testManifest(), testRawManifest);
        ArgumentCaptor<ShipmentItem> saved =
                ArgumentCaptor.forClass(ShipmentItem.class);

        String expectedKey = "manifests/" + testCarrierId + "/"
                + result.shipmentRef() + ".json";

        InOrder order = inOrder(shipments, archive, tariffClient);
        order.verify(shipments).manifestExists(testManifestNo);
        order.verify(archive).archive(eq(expectedKey), same(testRawManifest));
        order.verify(tariffClient).findTariff("TRF-1");
        order.verify(tariffClient).findTariff("TRF-2");
        order.verify(shipments).put(saved.capture());

        ShipmentItem item = saved.getValue();
        assertThat(UUID.fromString(item.shipmentRef()).toString())
                .isEqualTo(item.shipmentRef());
        assertThat(item.shipmentRef()).isEqualTo(result.shipmentRef());
        assertThat(item.manifestNo()).isEqualTo(testManifestNo);
        assertThat(item.carrierId()).isEqualTo(testCarrierId);
        assertThat(item.dispatchDate()).isEqualTo(LocalDate.parse("2026-11-20"));
        assertThat(item.registeredAt()).isEqualTo(clock.instant());
        assertThat(item.state()).isEqualTo(ShipmentState.REGISTERED);
        assertThat(item.parcelCount()).isEqualTo(2);
        assertThat(item.totalCharge()).isEqualByComparingTo("16.99");
        assertThat(item.manifestKey()).isEqualTo(expectedKey);

        assertThat(result.totalCharge()).isEqualByComparingTo("16.99");
        assertThat(result.parcelCount()).isEqualTo(2);
        assertThat(result.manifestKey()).isEqualTo(expectedKey);
        assertThat(result.parcels()).hasSize(2);

        ParcelCharge first = result.parcels().get(0);
        ParcelCharge second = result.parcels().get(1);

        assertThat(first.parcelNo()).isEqualTo(1);
        assertThat(first.tariffCode()).isEqualTo("TRF-1");
        assertThat(first.rating()).isEqualTo(Rating.RATED);
        assertThat(first.charge()).isEqualByComparingTo("8.25");

        assertThat(second.parcelNo()).isEqualTo(2);
        assertThat(second.tariffCode()).isEqualTo("TRF-2");
        assertThat(second.rating()).isEqualTo(Rating.RATED);
        assertThat(second.charge()).isEqualByComparingTo("8.74");

        verify(archive, never()).remove(anyString());
    }

    /** Checks that an unknown tariff keeps its parcel but adds no charge. */
    @Test
    void unknownTariffLeavesTheParcelUnrated() {
        when(tariffClient.findTariff("TRF-1"))
                .thenReturn(Optional.of(testStandardTariff()));
        when(tariffClient.findTariff("TRF-2")).thenReturn(Optional.empty());

        ShipmentRecord result = service.register(testManifest(), testRawManifest);

        assertThat(result.parcelCount()).isEqualTo(2);
        assertThat(result.parcels()).hasSize(2);
        assertThat(result.totalCharge()).isEqualByComparingTo("8.25");

        ParcelCharge unrated = result.parcels().get(1);
        assertThat(unrated.parcelNo()).isEqualTo(2);
        assertThat(unrated.tariffCode()).isEqualTo("TRF-2");
        assertThat(unrated.weightKg()).isEqualByComparingTo("0.8");
        assertThat(unrated.rating()).isEqualTo(Rating.UNRATED);
        assertThat(unrated.serviceName()).isNull();
        assertThat(unrated.baseFee()).isNull();
        assertThat(unrated.pricePerKg()).isNull();
        assertThat(unrated.fuelSurchargeRate()).isNull();
        assertThat(unrated.charge()).isNull();

        ArgumentCaptor<ShipmentItem> saved =
                ArgumentCaptor.forClass(ShipmentItem.class);
        verify(shipments).put(saved.capture());
        assertThat(saved.getValue().parcelCount()).isEqualTo(2);
        assertThat(saved.getValue().totalCharge()).isEqualByComparingTo("8.25");
        verify(archive).archive(eq(result.manifestKey()), same(testRawManifest));
    }

    /** Checks that duplicates are rejected before writes or tariff calls. */
    @Test
    void duplicateManifestIsRejectedBeforeAnythingIsWritten() {
        when(shipments.manifestExists(testManifestNo)).thenReturn(true);

        assertThatThrownBy(() -> service.register(testManifest(), testRawManifest))
                .isInstanceOf(DuplicateManifestException.class);

        verify(shipments, never()).put(any());
        verifyNoInteractions(archive, tariffClient);
    }

    /** Checks that a failed summary write removes the archive afterwards. */
    @Test
    void failedIndexWriteRemovesTheArchivedManifest() {
        stubKnownTariffs();
        RuntimeException failure = new IllegalStateException("Write failed");
        doThrow(failure).when(shipments).put(any(ShipmentItem.class));

        assertThatThrownBy(() -> service.register(testManifest(), testRawManifest))
                .isSameAs(failure);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        InOrder order = inOrder(archive, shipments);
        order.verify(archive).archive(key.capture(), same(testRawManifest));
        order.verify(shipments).put(any(ShipmentItem.class));
        order.verify(archive).remove(key.getValue());
    }

    /** Checks that each parcel is rounded before its charge enters the total. */
    @Test
    void totalUsesRoundedParcelCharges() {
        Tariff tariff = new Tariff(
                "TRF-1", "Rounding boundary",
                new BigDecimal("1.00"),
                new BigDecimal("0.005"),
                BigDecimal.ZERO
        );
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(tariff));

        DispatchManifest manifest = manifestWith(
                new ParcelDto("TRF-1", BigDecimal.ONE),
                new ParcelDto("TRF-1", BigDecimal.ONE)
        );

        // This unit test supplies the parsed DTO directly; parsing is tested separately.
        ShipmentRecord result = service.register(manifest, testRawManifest);

        assertThat(result.parcels().get(0).charge()).isEqualByComparingTo("1.01");
        assertThat(result.parcels().get(1).charge()).isEqualByComparingTo("1.01");

        // Rounding only the final total would incorrectly give 2.01.
        assertThat(result.totalCharge()).isEqualByComparingTo("2.02");

        ArgumentCaptor<ShipmentItem> saved =
                ArgumentCaptor.forClass(ShipmentItem.class);
        verify(shipments).put(saved.capture());
        assertThat(saved.getValue().totalCharge()).isEqualByComparingTo("2.02");
    }

    /** Checks that a shipment can be registered even if no tariff is available. */
    @Test
    void allUnknownTariffsProduceARegisteredShipmentWithZeroTotal() {
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.empty());
        when(tariffClient.findTariff("TRF-2")).thenReturn(Optional.empty());

        ShipmentRecord result = service.register(testManifest(), testRawManifest);

        assertThat(result.state()).isEqualTo(ShipmentState.REGISTERED);
        assertThat(result.parcelCount()).isEqualTo(2);
        assertThat(result.parcels()).hasSize(2);
        assertThat(result.totalCharge()).isEqualByComparingTo("0.00");
        assertThat(result.totalCharge().scale()).isEqualTo(2);

        for (ParcelCharge parcel : result.parcels()) {
            assertThat(parcel.rating()).isEqualTo(Rating.UNRATED);
            assertThat(parcel.charge()).isNull();
            assertThat(parcel.serviceName()).isNull();
        }

        ArgumentCaptor<ShipmentItem> saved =
                ArgumentCaptor.forClass(ShipmentItem.class);
        verify(shipments).put(saved.capture());
        assertThat(saved.getValue().parcelCount()).isEqualTo(2);
        assertThat(saved.getValue().totalCharge()).isEqualByComparingTo("0.00");
    }

    /** Checks that an archive failure stops pricing and the summary write. */
    @Test
    void failedArchiveStopsPricingAndIndexing() {
        RuntimeException failure = new IllegalStateException("Archive write failed");
        doThrow(failure).when(archive).archive(anyString(), same(testRawManifest));

        assertThatThrownBy(() -> service.register(testManifest(), testRawManifest))
                .isSameAs(failure);

        verifyNoInteractions(tariffClient);
        verify(shipments, never()).put(any(ShipmentItem.class));
    }

    /** Checks cleanup when pricing throws before the summary can be written. */
    @Test
    void unexpectedPricingFailureRemovesTheArchive() {
        RuntimeException failure = new IllegalStateException("Pricing failed");
        when(tariffClient.findTariff("TRF-1")).thenThrow(failure);

        assertThatThrownBy(() -> service.register(testManifest(), testRawManifest))
                .isSameAs(failure);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(archive).archive(key.capture(), same(testRawManifest));
        verify(archive).remove(key.getValue());
        verify(shipments, never()).put(any(ShipmentItem.class));
    }

    /** Checks that cleanup failure does not replace the original write error. */
    @Test
    void failedCleanupPreservesTheOriginalWriteFailure() {
        stubKnownTariffs();

        RuntimeException writeFailure = new IllegalStateException("Index write failed");
        RuntimeException cleanupFailure =
                new IllegalStateException("Archive removal failed");

        doThrow(writeFailure).when(shipments).put(any(ShipmentItem.class));
        doThrow(cleanupFailure).when(archive).remove(anyString());

        assertThatThrownBy(() -> service.register(testManifest(), testRawManifest))
                .isSameAs(writeFailure);

        ArgumentCaptor<String> key = ArgumentCaptor.forClass(String.class);
        verify(archive).archive(key.capture(), same(testRawManifest));
        verify(archive).remove(key.getValue());
    }
}