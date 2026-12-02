package de.campusshop.dispatch.service;

import de.campusshop.dispatch.dto.ShipmentSummary;
import de.campusshop.dispatch.exception.ShipmentNotFoundException;
import de.campusshop.dispatch.mapper.ManifestMapper;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * Read and delete operations on registered shipments through repository interfaces.
 * Unknown shipments end in {@code ShipmentNotFoundException} (404).
 *
 * Deletion Policy - The implementation will delete both shipment item in DynamoDB and delete the
 * raw manifest in S3. The controller will return `204 No Content` after deletion.
 */
@Service
public class ShipmentQueryService {

    private static final Logger log = LoggerFactory.getLogger(ShipmentQueryService.class);

    private final ShipmentRepository shipments;
    private final ManifestArchive archive;
    private final ManifestMapper mapper;

    public ShipmentQueryService(ShipmentRepository shipments, ManifestArchive archive, ManifestMapper mapper) {
        this.shipments = shipments;
        this.archive = archive;
        this.mapper = mapper;
    }

    /** Stored Shipment summary is returned
     * @throws ShipmentNotFoundException if shipment does not exist
     */
    public ShipmentSummary find(String shipmentRef) {
        return shipments.get(shipmentRef)
                .map(mapper::toSummary)
                .orElseThrow(() -> new ShipmentNotFoundException(shipmentRef));
    }

    /** Returns carrier's shipment summaries in oldest dispatch date order. Repository
     * provides ordering and this method maps the results
     */
    public List<ShipmentSummary> listByCarrier(String carrierId) {
        // keep order while converting items into response DTOs
        return shipments.listByCarrier(carrierId).stream()
                .map(mapper::toSummary)
                .toList();
    }

    /** Finds S£ key and returns archived bytes
     * @throws ShipmentNotFoundException if shipment or archive is missing
     */
    public byte[] manifest(String shipmentRef) {
        ShipmentItem shipment = shipments.get(shipmentRef).orElseThrow(() -> new ShipmentNotFoundException(shipmentRef));

        return archive.fetch(shipment.manifestKey()).orElseThrow(() -> new ShipmentNotFoundException(shipmentRef));
   }

   /** Delete both archived manifest and shipment item
    * @throws ShipmentNotFoundException if shipment doesn't exist
    */
    public void delete(String shipmentRef) {
        ShipmentItem shipment = shipments.get(shipmentRef).orElseThrow(() -> new ShipmentNotFoundException(shipmentRef));

        // remove archive first, if throws then summary still available
        archive.remove(shipment.manifestKey());
        shipments.remove(shipmentRef);

        log.info("Shipment shipmentRef={} manifestNo={} has been deleted",  shipmentRef, shipment.manifestNo());
    }
}
