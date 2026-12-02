package de.campusshop.dispatch.mapper;

import de.campusshop.dispatch.dto.ParcelCharge;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.dto.ShipmentSummary;
import de.campusshop.dispatch.dto.TariffResponse;
import de.campusshop.dispatch.model.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;


/**
 * Checks the response mappings required by CW2 section 2.2.
 * Uses plain objects without starting Spring or calling external services.
 */
public class ManifestMapperTest {
    private ManifestMapper testMapper = new ManifestMapper();

    private final String testShipmentRef = "1f2e3d4c-5b6a-4789-8abc-def012345678";
    private final String testManifestNo = "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8";
    private final String testCarrierId = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";
    private final String testManifestKey = "manifests/" + testCarrierId + "/" + testShipmentRef + ".json";

    // Fixed summary data for easy comparison
    private ShipmentItem testShipmentItem() {
        return new ShipmentItem(
                testShipmentRef,
                testManifestNo,
                testCarrierId,
                LocalDate.parse("2026-11-20"),
                Instant.parse("2026-11-20T09:15:00Z"),
                ShipmentState.REGISTERED,
                2,
                new BigDecimal("8.25"),
                testManifestKey
        );
    }

    private Tariff testTariff() {
        return new Tariff(
                "TRF-1",
                "Standard",
                new BigDecimal("4.50"),
                new BigDecimal("1.20"),
                new BigDecimal("0.10")
            );
    }

    /** Checks that the external response supplies all internal pricing fields. */
    @Test
    void toTariffCopiesPricingFields() {
        TariffResponse testResponse = new TariffResponse(
                "TRF-1",
                "Standard",
                new BigDecimal("4.50"),
                new BigDecimal("1.20"),
                new BigDecimal("0.10"),
                2
        );

        Tariff testTariff = testMapper.toTariff(testResponse);
        assertThat(testTariff).isEqualTo(testTariff());
    }

    /** Checks that a rated parcel includes its tariff details and charge. */
    @Test
    void toParcelChargeMapsRatedParcel() {
        RatedParcel testParcel = new RatedParcel(
                1,
                "TRF-1",
                new BigDecimal("2.5"),
                testTariff(),
                new BigDecimal("8.25")
        );
        ParcelCharge testResult = testMapper.toParcelCharge(testParcel);
        assertThat(testResult).isEqualTo(new ParcelCharge(
                1,
                "TRF-1",
                "Standard",
                new BigDecimal("2.5"),
                new BigDecimal("4.50"),
                new BigDecimal("1.20"),
                new BigDecimal("0.10"),
                new BigDecimal("8.25"),
                Rating.RATED
        ));
    }

    /** Checks that an unrated parcel is retained with null pricing fields. */
    @Test
    void toParcelChargeKeepsUnratedParcelNull() {
        RatedParcel testParcel = new RatedParcel(
                2,
                "TRF-833",
                new BigDecimal("1.0"),
                null,
                null
        );

        ParcelCharge testResult = testMapper.toParcelCharge(testParcel);
        assertThat(testResult).isEqualTo(new ParcelCharge(
                2,
                "TRF-833",
                null,
                new BigDecimal("1.0"),
                null,
                null,
                null,
                null,
                Rating.UNRATED
        ));
    }

    /** Checks that the full response contains the summary and both parcel results. */
    @Test
    void toRecordCopiesShipmentsAndParcels() {
        RatedParcel testRated = new RatedParcel(
                1,
                "TRF-1",
                new BigDecimal("2.5"),
                testTariff(),
                new BigDecimal("8.25")
        );
        RatedParcel testUnrated = new RatedParcel(
                2,
                "TRF-833",
                new BigDecimal("1.0"),
                null,
                null
        );

        ShipmentRecord testRecord = testMapper.toRecord(
                testShipmentItem(),
                List.of(testRated, testUnrated)
        );

        assertThat(testRecord.shipmentRef()).isEqualTo(testShipmentRef);
        assertThat(testRecord.manifestNo()).isEqualTo(testManifestNo);
        assertThat(testRecord.carrierId()).isEqualTo(testCarrierId);
        assertThat(testRecord.dispatchDate()).isEqualTo(LocalDate.parse("2026-11-20"));
        assertThat(testRecord.registeredAt()).isEqualTo(Instant.parse("2026-11-20T09:15:00Z"));
        assertThat(testRecord.state()).isEqualTo(ShipmentState.REGISTERED);
        assertThat(testRecord.parcelCount()).isEqualTo(2);
        assertThat(testRecord.totalCharge()).isEqualByComparingTo("8.25");
        assertThat(testRecord.manifestKey()).isEqualTo(testManifestKey);
        assertThat(testRecord.parcels()).containsExactly(testMapper.toParcelCharge(testRated), testMapper.toParcelCharge(testUnrated));

    }

    /** Checks that the summary contains the stored shipment fields. */
    @Test
    void toSummaryCopiesShipmentFields() {
        ShipmentSummary testSummary = testMapper.toSummary(testShipmentItem());

        assertThat(testSummary).isEqualTo(new ShipmentSummary(
                testShipmentRef,
                testManifestNo,
                testCarrierId,
                LocalDate.parse("2026-11-20"),
                Instant.parse("2026-11-20T09:15:00Z"),
                ShipmentState.REGISTERED,
                2,
                new BigDecimal("8.25"),
                testManifestKey
        ));
    }

}
