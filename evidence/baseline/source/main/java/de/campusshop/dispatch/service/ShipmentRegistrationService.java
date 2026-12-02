package de.campusshop.dispatch.service;

import de.campusshop.dispatch.client.TariffClient;
import de.campusshop.dispatch.dto.DispatchManifest;
import de.campusshop.dispatch.dto.ParcelDto;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.exception.DuplicateManifestException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.RatedParcel;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.model.Tariff;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ManifestKeys;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Registers in order asked by CW2 section 3.3 - check duplicates, archive original request,
 * price parcels, then store shipment summary.
 * Dependencies are supplied through constructor so tests can replace storage and tariff
 * lookups with mocks.
 */
@Service
public class ShipmentRegistrationService {

    private static final Logger log = LoggerFactory.getLogger(ShipmentRegistrationService.class);

    private final ShipmentRepository shipments;
    private final ManifestArchive archive;
    private final TariffClient tariffClient;
    private final ChargeCalculator calculator;
    private final ManifestMapper mapper;
    private final Clock clock;

    public ShipmentRegistrationService(ShipmentRepository shipments, ManifestArchive archive, TariffClient tariffClient,
                                       ChargeCalculator calculator, ManifestMapper mapper, Clock clock) {
        this.shipments = shipments;
        this.archive = archive;
        this.tariffClient = tariffClient;
        this.calculator = calculator;
        this.mapper = mapper;
        this.clock = clock;
    }

    /**
     * Registers a manifest, already parsed and validated. UNRATED parcels don't add to total
     * charge. If pricing or summary write throws after archiving then archived manifest is
     * attempted to be removed before throwing original error again.
     *
     * @param manifest    the parsed and validated manifest
     * @param rawManifest the request body exactly as received; this is what goes to S3
     * @return shipment details and result for every parcel
     * @throws DuplicateManifestException if manifest no. already exists
     */
    public ShipmentRecord register(DispatchManifest manifest, byte[] rawManifest) {
        // rejects duplicates before doing anything
        if (shipments.manifestExists(manifest.manifestNo())) {
            log.warn("Duplicate imported manifest manifestNo={}", manifest.manifestNo());
            throw new DuplicateManifestException(manifest.manifestNo());
        }

        String shipmentRef = UUID.randomUUID().toString();
        String carrierId = manifest.carrier().carrierId();
        String manifestKey = ManifestKeys.keyFor(carrierId, shipmentRef);

        try {
            // archives original bytes before pricing so unknown JSON fields survive.
            archive.archive(manifestKey, rawManifest);
        } catch (RuntimeException e) {
            log.error("Failed to archive manifest shipmentRef={} manifestNo={}", shipmentRef, manifest.manifestNo(), e);
            throw e;
        }

        List<RatedParcel> ratedParcelList = new ArrayList<>();
        ShipmentItem item;

        try {
            BigDecimal totalCharge = new BigDecimal("0.00");
            int parcelNo = 1;   // parcel no. follow their position, starting at 1

            for (ParcelDto parcel : manifest.parcels()) {
                Optional<Tariff> tariff = tariffClient.findTariff(parcel.tariffCode());

                if (tariff.isPresent()) {
                    Tariff matchedTariff = tariff.get();
                    // rounds each parcel before adding to total
                    BigDecimal calculatedCharge = calculator.charge(matchedTariff, parcel.weightKg());

                    ratedParcelList.add(new RatedParcel(
                            parcelNo,
                            parcel.tariffCode(),
                            parcel.weightKg(),
                            matchedTariff,
                            calculatedCharge
                    ));
                    totalCharge = totalCharge.add(calculatedCharge);

                } else {
                    // missing tariff doesn't reject shipment
                    ratedParcelList.add(new RatedParcel(
                            parcelNo,
                            parcel.tariffCode(),
                            parcel.weightKg(),
                            null,
                            null
                    ));

                    log.warn("Unrated parcel shipmentRef={} parcelNo{} tariffCode={}",
                            shipmentRef, parcelNo, parcel.tariffCode());
                }

                parcelNo++;
            }

            // store summary and S3 key in DynamoDB (parcelCOunt includes rate + unrated parcels)
            item = new ShipmentItem(
                    shipmentRef,
                    manifest.manifestNo(),
                    carrierId,
                    manifest.dispatchDate(),
                    clock.instant(),    // injected clock so tests can fix registration time
                    ShipmentState.REGISTERED,
                    manifest.parcels().size(),
                    totalCharge,
                    manifestKey
            );

            // summary written after all parcels are processed
            shipments.put(item);
        } catch (RuntimeException e) {  // raw manifest already archived so try remove it
            log.error("Registration failed shipmentRef={} manifestNo={}",  shipmentRef, manifest.manifestNo(), e);

            try {
                archive.remove(manifestKey);
                log.info("After failure removed archived manifest shipmentRef={}",  shipmentRef);
            } catch (RuntimeException cleanupFailure) {     // log cleanup failure separate, so doesn't replace og error
                log.error("Archived manifest could not be removed shipmentRef={} manifestKey={}",  shipmentRef, manifest.manifestNo(), cleanupFailure);
            }

            throw e;    // original error for the API error handler
        }

        log.info("Shipment registered shipmentRef={} manifestNo={} parcelCount={} totalCharge={}",
                shipmentRef, manifest.manifestNo(), item.parcelCount(), item.totalCharge());

        return mapper.toRecord(item, ratedParcelList);  // both storage steps completed -> build full registration response

    }
}
