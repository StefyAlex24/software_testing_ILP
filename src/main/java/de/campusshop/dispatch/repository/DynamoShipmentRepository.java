package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;

import javax.naming.directory.Attribute;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/**
 * DynamoDB implementation of {@link ShipmentRepository}. The table and both GSIs are pre-created by
 * the environment; never create them here. Use {@code GetItem} and {@code Query} only — no
 * {@code Scan}.
 *
 * Stores shipment summaries and their S3 archive keys in DynamoDB. shipmentRef used for direct lookups
 * , manifest-index for duplicate checks and carrier-dispatch-index for carreir listings
 *
 * <ul>
 *   <li>partition key {@code shipmentRef};</li>
 *   <li>{@code manifest-index}: partition key {@code manifestNo} (duplicate check);</li>
 *   <li>{@code carrier-dispatch-index}: partition key {@code carrierId}, sort key {@code dispatchDate}.</li>
 * </ul>
 *
 */
@Repository
@Profile("!inmemory")
public class DynamoShipmentRepository implements ShipmentRepository {

    static final String MANIFEST_INDEX = "manifest-index";
    static final String CARRIER_DISPATCH_INDEX = "carrier-dispatch-index";

    private final DynamoDbClient dynamo;
    private final String table;

    public DynamoShipmentRepository(DynamoDbClient dynamo, DispatchProperties properties) {
        this.dynamo = dynamo;
        this.table = properties.shipments().table();
    }

    /** Writes shipment summary using the attribute names and types (specified in CW2 section 4.2) */
    @Override
    public void put(ShipmentItem item) {
        Map<String, AttributeValue> attributes = new HashMap<>();

        // S = String, N = Number (in DynamoDB)
        attributes.put("shipmentRef", AttributeValue.fromS(item.shipmentRef()));
        attributes.put("manifestNo", AttributeValue.fromS(item.manifestNo()));
        attributes.put("carrierId", AttributeValue.fromS(item.carrierId()));
        attributes.put("dispatchDate", AttributeValue.fromS(item.dispatchDate().toString()));
        attributes.put("registeredAt", AttributeValue.fromS(item.registeredAt().toString()));
        attributes.put("state", AttributeValue.fromS(item.state().name()));
        attributes.put("parcelCount", AttributeValue.fromN(Integer.toString(item.parcelCount())));
        // SDK accepts no. text, but fromN stores it as a numeric attribute we keep charge out of scientific notation
        attributes.put("totalCharge", AttributeValue.fromN(item.totalCharge().toPlainString()));
        attributes.put("manifestKey", AttributeValue.fromS(item.manifestKey()));

        dynamo.putItem(PutItemRequest.builder().tableName(table).item(attributes).build());
    }

    /** Retrieves shipment by its partition key
     * @return mapped shipment, or empty if no matching item
     */
    @Override
    public Optional<ShipmentItem> get(String shipmentRef) {
        Map<String, AttributeValue> item = dynamo.getItem(
                GetItemRequest.builder()
                        .tableName(table)
                        .key(Map.of("shipmentRef", AttributeValue.fromS(shipmentRef)))
                        .build())
                        .item();

        // absent item gives normal result
        if (item == null || item.isEmpty()) {
            return Optional.empty();
        }

        return Optional.of(toShipment(item));
    }

    /** Checks manifest-index for an existing manifest number
     * One matching item is enough to identify a duplicate */
    @Override
    public boolean manifestExists(String manifestNo) {
        QueryResponse queryResponse = dynamo.query(
                QueryRequest.builder()
                        .tableName(table).indexName(MANIFEST_INDEX)
                        .keyConditionExpression("manifestNo = :m")  // placeholder for incoming manifest no.
                        .expressionAttributeValues(Map.of(":m", AttributeValue.fromS(manifestNo)))
                        .limit(1)
                        .build());

        return queryResponse.count() > 0;
    }

    /** Retrieves every shipment for the carrier, ordered by dispatchDate
     * Paginator follows further result pages as required by Appendix D
     */
    @Override
    public List<ShipmentItem> listByCarrier(String carrierId) {
        QueryRequest queryRequest = QueryRequest.builder()
                .tableName(table)
                .indexName(CARRIER_DISPATCH_INDEX)
                .keyConditionExpression("carrierId = :c")
                .expressionAttributeValues(Map.of(":c", AttributeValue.fromS(carrierId)))
                .scanIndexForward(true)
                .build();

        // as per appendix D, following every page of query results
        List<ShipmentItem> shipments = new ArrayList<>();

        // DynamoDB can split result into pages so collect items from every page
        for (QueryResponse page : dynamo.queryPaginator(queryRequest)) {
            for (Map<String, AttributeValue> item : page.items()) {
                shipments.add(toShipment(item));
            }
        }

        return shipments;
    }

    /** Deletes summary using shipmentRef as partition key (archive deletion handled separately) */
    @Override
    public void remove(String shipmentRef) {
        dynamo.deleteItem((DeleteItemRequest.builder()
                .tableName(table)
                .key(Map.of("shipmentRef", AttributeValue.fromS(shipmentRef)))
                .build()));
    }

    /** Convert DynamoDB attributes back into domain record, reading the dates and no. using
     * their orginal Java types. */
    private ShipmentItem toShipment(Map<String, AttributeValue> item) {
        // case sensitive
        return new ShipmentItem(
                item.get("shipmentRef").s(),
                item.get("manifestNo").s(),
                item.get("carrierId").s(),
                LocalDate.parse(item.get("dispatchDate").s()),
                Instant.parse(item.get("registeredAt").s()),
                ShipmentState.valueOf(item.get("state").s()),
                Integer.parseInt(item.get("parcelCount").n()),
                new BigDecimal(item.get("totalCharge").n()),
                item.get("manifestKey").s());
    }
}
