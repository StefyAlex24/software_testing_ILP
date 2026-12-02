package de.campusshop.dispatch.mapper;

import de.campusshop.dispatch.dto.ParcelCharge;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.dto.ShipmentSummary;
import de.campusshop.dispatch.dto.TariffResponse;
import de.campusshop.dispatch.model.RatedParcel;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.Tariff;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Converts tariff responses into internal model. Shipment data into response DTOs required by
 * CW2 section 2.2. Service handles pricing and storage, this class class copies the results
 * into the fields returned by the API.
 */
@Component
public class ManifestMapper {

    /** External tariff JSON to the internal {@link Tariff}.
     * Copies tariff fields needed for pricing (transitDays excluded because internal Tariff
     * doesn't use it).
     */
    public Tariff toTariff(TariffResponse response) {
        return new  Tariff(
                response.tariffCode(),
                response.serviceName(),
                response.baseFee(),
                response.pricePerKg(),
                response.fuelSurchargeRate()
        );
    }

    /** Builds response for one parcel. For an UNRATED parcel all tariff fields and the
     * charge are null.
     */
    public ParcelCharge toParcelCharge(RatedParcel parcel) {
        Tariff tariff = parcel.tariff();

        // keep parcel details even if tariff not found, unavailable charges are null
        if (tariff == null) {
            return new  ParcelCharge(
                    parcel.parcelNo(),
                    parcel.tariffCode(),
                    null,
                    parcel.weightKg(),
                    null,
                    null,
                    null,
                    null,
                    parcel.rating()
            );
        }

        return new ParcelCharge(
                parcel.parcelNo(),
                parcel.tariffCode(),
                tariff.serviceName(),
                parcel.weightKg(),
                tariff.baseFee(),
                tariff.pricePerKg(),
                tariff.fuelSurchargeRate(),
                parcel.charge(),
                parcel.rating()
        );
    }

    /** Builds the full registration response from stored shipment summary and all parcels */
    public ShipmentRecord toRecord(ShipmentItem item, List<RatedParcel> parcels) {
        // converts each parcel into its response DTO, keeping anifest order
        List<ParcelCharge> parcelCharges = parcels.stream()
                .map(this::toParcelCharge)
                .toList();

        return new ShipmentRecord(
                item.shipmentRef(),
                item.manifestNo(),
                item.carrierId(),
                item.dispatchDate(),
                item.registeredAt(),
                item.state(),
                item.parcelCount(),
                item.totalCharge(),
                item.manifestKey(),
                parcelCharges
        );
    }

    /** Builds the response used by the shipment lookup adn carrier listing. Contains stored
     * shipment fields without individual parcels */
    public ShipmentSummary toSummary(ShipmentItem item) {
        return new ShipmentSummary(
                item.shipmentRef(),
                item.manifestNo(),
                item.carrierId(),
                item.dispatchDate(),
                item.registeredAt(),
                item.state(),
                item.parcelCount(),
                item.totalCharge(),
                item.manifestKey()
        );
    }
}
