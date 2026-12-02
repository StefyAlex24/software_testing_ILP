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
import org.junit.jupiter.api.Disabled;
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

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/**
 * Unit tests for {@link ShipmentRegistrationService} with <b>mocked</b> repository, archive and
 * tariff client. Cover the success path, the UNRATED path, the duplicate path and the clean-up when
 * the DynamoDB write fails. The mocks are wired for you below.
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


    private final String testShipmentRef = "1f2e3d4c-5b6a-4789-8abc-def012345678";
    private final String testManifestNo = "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8";
    private final String testCarrierId = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";
    private final String testManifestKey = "manifests/" + testCarrierId + "/" + testShipmentRef + ".json";
    private final Clock clock = Clock.fixed(Instant.parse("2026-11-20T09:15:00Z"), ZoneOffset.UTC); // fix time so registeredAt has a predictable value in every test

    // keep raw request bytes separate from FTO so archive call can be checked without losing unknown fields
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
               { "tariffCode": "TRF-1", "weightKg": 2.5 },
               { "tariffCode": "TRF-2", "weightKg": 0.8 }
             ],
             "carrierInternalNotes": "must be preserved in the archived manifest"
            }
            """.getBytes(StandardCharsets.UTF_8);

    // supply mocks directly through constructor (so no Spring context needed)
    @BeforeEach
    void setUp() {
        service = new ShipmentRegistrationService(shipments, archive, tariffClient, new ChargeCalculator(),
                new ManifestMapper(), clock);
    }

    private DispatchManifest testManifest() {
        return new DispatchManifest(
                testManifestNo,
                new CarrierDto(
                        testCarrierId,
                        "Campus Couriers",
                        "ops@campus-couriers.example"
                ),
                LocalDate.parse("2026-11-20"),
                "EDI-01",
                List.of(
                        new ParcelDto("TRF-1", new BigDecimal("2.5")),
                        new ParcelDto("TRF-2", new BigDecimal("0.8"))
                )
        );
    }

    private Tariff testStandardTariff() {
        return new Tariff(
                "TRF-1",
                "Standard",
                new BigDecimal("4.50"),
                new BigDecimal("1.20"),
                new BigDecimal("0.10")
        );
    }

    private Tariff testExpressTariff() {
        return new Tariff(
                "TRF-2",
                "Express",
                new BigDecimal("6.00"),
                new BigDecimal("2.00"),
                new BigDecimal("0.15")
        );
    }

    /** Makes both tariff lookups return predictable pricing data. */
    private void stubKnownTariffs() {
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(testStandardTariff()));
        when(tariffClient.findTariff("TRF-2")).thenReturn(Optional.of(testExpressTariff()));
    }

    /** Checks the successful registration order, stored summary and parcel results. */
    @Test
    void registersArchivesAndIndexesAShipment() {
        when(shipments.manifestExists(testManifestNo)).thenReturn(false);
        stubKnownTariffs();

        ShipmentRecord testResponse = service.register(testManifest(), testRawManifest);

        ArgumentCaptor<ShipmentItem> saved = ArgumentCaptor.forClass(ShipmentItem.class);

        String expectedKey = "manifests/" + testCarrierId + "/" + testResponse.shipmentRef() + ".json";

        InOrder order = inOrder(shipments, archive, tariffClient);
        order.verify(shipments).manifestExists(testManifestNo);
        order.verify(archive).archive(eq(expectedKey), same(testRawManifest));
        order.verify(tariffClient).findTariff("TRF-1");
        order.verify(tariffClient).findTariff("TRF-2");
        order.verify(shipments).put(saved.capture());

        ShipmentItem savedItem = saved.getValue();

        assertThat(UUID.fromString(savedItem.shipmentRef()).toString()).isEqualTo(savedItem.shipmentRef());
        assertThat(savedItem.shipmentRef()).isEqualTo(testResponse.shipmentRef());
        assertThat(savedItem.manifestNo()).isEqualTo(testManifestNo);
        assertThat(savedItem.carrierId()).isEqualTo(testCarrierId);
        assertThat(savedItem.dispatchDate()).isEqualTo(LocalDate.parse("2026-11-20"));
        assertThat(savedItem.registeredAt()).isEqualTo(clock.instant());
        assertThat(savedItem.state()).isEqualTo(ShipmentState.REGISTERED);
        assertThat(savedItem.parcelCount()).isEqualTo(2);
        assertThat(savedItem.totalCharge()).isEqualByComparingTo("16.99");
        assertThat(savedItem.manifestKey()).isEqualTo(expectedKey);

        assertThat(testResponse.totalCharge()).isEqualByComparingTo("16.99");
        assertThat(testResponse.parcelCount()).isEqualTo(2);
        assertThat(testResponse.manifestKey()).isEqualTo(expectedKey);
        assertThat(testResponse.parcels()).hasSize(2);

        ParcelCharge first = testResponse.parcels().get(0);
        ParcelCharge second = testResponse.parcels().get(1);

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

    /** Checks that a failed tariff lookup keeps the parcel but excludes it from the total charge */
    @Test
    void unknownTariffLeavesTheParcelUnrated() {
        when(tariffClient.findTariff("TRF-1")).thenReturn(Optional.of(testStandardTariff()));
        when(tariffClient.findTariff("TRF-2")).thenReturn(Optional.empty());

        ShipmentRecord testResponse = service.register(testManifest(), testRawManifest);

        assertThat(testResponse.parcelCount()).isEqualTo(2);
        assertThat(testResponse.parcels()).hasSize(2);
        assertThat(testResponse.totalCharge()).isEqualByComparingTo("8.25");

        ParcelCharge testUnrated = testResponse.parcels().get(1);
        assertThat(testUnrated.parcelNo()).isEqualTo(2);
        assertThat(testUnrated.tariffCode()).isEqualTo("TRF-2");
        assertThat(testUnrated.weightKg()).isEqualByComparingTo("0.8");
        assertThat(testUnrated.rating()).isEqualTo(Rating.UNRATED);
        assertThat(testUnrated.serviceName()).isNull();
        assertThat(testUnrated.baseFee()).isNull();
        assertThat(testUnrated.pricePerKg()).isNull();
        assertThat(testUnrated.fuelSurchargeRate()).isNull();
        assertThat(testUnrated.charge()).isNull();

        ArgumentCaptor<ShipmentItem> saved = ArgumentCaptor.forClass(ShipmentItem.class);
        verify(shipments).put(saved.capture());

        assertThat(saved.getValue().parcelCount()).isEqualTo(2);
        assertThat(saved.getValue().totalCharge()).isEqualByComparingTo("8.25");
        verify(archive).archive(eq(testResponse.manifestKey()), same(testRawManifest));

    }

    /** Checks that duplicates are rejected before storage writes or tariff calls. */
    @Test
    void duplicateManifestIsRejectedBeforeAnythingIsWritten() {
            when(shipments.manifestExists(testManifestNo)).thenReturn(true);

            assertThatThrownBy(() -> service.register(testManifest(), testRawManifest)).isInstanceOf(DuplicateManifestException.class);

            verify(shipments, never()).put(any());
            verifyNoInteractions(archive, tariffClient);
         }

    /** Forces the summary write to fail and checks that the previously
     * archived key is removed and the original exception is rethrown. */
    @Test
    void failedIndexWriteRemovesTheArchivedManifest() {
        stubKnownTariffs();

        RuntimeException failure = new IllegalStateException("Write Failed");
        doThrow(failure).when(shipments).put(any(ShipmentItem.class));

        assertThatThrownBy(() -> service.register(testManifest(), testRawManifest)).isSameAs(failure);

        ArgumentCaptor<String> archivedKey =  ArgumentCaptor.forClass(String.class);

        InOrder order = inOrder(archive, shipments);
        order.verify(archive).archive(archivedKey.capture(), same(testRawManifest));
        order.verify(shipments).put(any(ShipmentItem.class));
        order.verify(archive).remove(archivedKey.getValue());
    }
}
