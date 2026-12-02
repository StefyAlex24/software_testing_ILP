package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import software.amazon.awssdk.services.dynamodb.DynamoDbClient;
import software.amazon.awssdk.services.dynamodb.model.*;
import software.amazon.awssdk.services.dynamodb.paginators.QueryIterable;

import javax.swing.text.AttributeSet;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.any;

/**
 * Checks DynamoDB requests and attribute mapping using mocked SDK responses.
 * Covers writes, lookups, duplicate checks, paged listings and deletion.
 * Actual storage and index behaviour are checked against LocalStack separately.
 */
@ExtendWith(MockitoExtension.class)
public class DynamoShipmentRepositoryTest {

    @Mock
    private DynamoDbClient testDynamo;
    // supplies controlled pages without contacting DynamoDB
    @Mock
    private QueryIterable testPages;

    private DynamoShipmentRepository testRepository;

    private final String testTable = "test-shipments";
    private final String testShipmentRef = "1f2e3d4c-5b6a-4789-8abc-def012345678";
    private final String testManifestNo = "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8";
    private final String testCarrierId = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";

    @BeforeEach
    void setUp() {
        DispatchProperties testProperties = new DispatchProperties(
                null,
                new DispatchProperties.Shipments(testTable),
                null);

        testRepository = new DynamoShipmentRepository(testDynamo, testProperties);
    }

    /** Builds the domain record expected for the supplied reference and date. */
    private ShipmentItem testShipment(String shipmentRef, String dispatchDate) {
        return new ShipmentItem(
                shipmentRef,
                testManifestNo,
                testCarrierId,
                LocalDate.parse(dispatchDate),
                Instant.parse("2026-11-20T09:15:00Z"),
                ShipmentState.REGISTERED,
                2,
                new BigDecimal("8.25"),
                "manifests/" + testCarrierId + "/" +  shipmentRef + ".json");
    }

    /** Builds the expected DynamoDB representation using explicit S and N types. */
    private Map<String, AttributeValue> testAttributes(String shipmentRef, String dispatchDate) {
        return Map.of(
                "shipmentRef", AttributeValue.fromS(shipmentRef),
                "manifestNo", AttributeValue.fromS(testManifestNo),
                "carrierId", AttributeValue.fromS(testCarrierId),
                "dispatchDate", AttributeValue.fromS(dispatchDate),
                "registeredAt", AttributeValue.fromS("2026-11-20T09:15:00Z"),
                "state", AttributeValue.fromS("REGISTERED"),
                "parcelCount",  AttributeValue.fromN("2"),
                "totalCharge",  AttributeValue.fromN("8.25"),
                "manifestKey", AttributeValue.fromS("manifests/" + testCarrierId + "/" +  shipmentRef + ".json"));
    }

    /** Checks the destination table and the complete stored attribute map. */
    @Test
    void putStoresSummaryWithCorrectAttributeType() {
        testRepository.put(testShipment(testShipmentRef, "2026-11-20"));

        ArgumentCaptor<PutItemRequest> testRequest = ArgumentCaptor.forClass(PutItemRequest.class);

        verify(testDynamo).putItem(testRequest.capture());
        assertThat(testRequest.getValue().tableName()).isEqualTo(testTable);
        assertThat(testRequest.getValue().item()).isEqualTo(testAttributes(testShipmentRef, "2026-11-20"));
    }

    /** Checks the lookup key and conversion from attributes to ShipmentItem. */
    @Test
    void getReturnsStoredShipment() {
        when(testDynamo.getItem(any(GetItemRequest.class)))
                .thenReturn(GetItemResponse.builder().item(testAttributes(testShipmentRef, "2026-11-20")).build());


        Optional<ShipmentItem> testResult = testRepository.get(testShipmentRef);

        assertThat(testResult).contains(testShipment(testShipmentRef, "2026-11-20"));

        ArgumentCaptor<GetItemRequest> testRequest = ArgumentCaptor.forClass(GetItemRequest.class);

        verify(testDynamo).getItem(testRequest.capture());
        assertThat(testRequest.getValue().tableName()).isEqualTo(testTable);
        assertThat(testRequest.getValue().key()).isEqualTo(Map.of("shipmentRef", AttributeValue.fromS(testShipmentRef)));
    }

    /** Checks that a missing item produces an empty Optional. */
    @Test
    void getReturnsEmptyOnNonExistentShipment() {
        when(testDynamo.getItem(any(GetItemRequest.class))).thenReturn(GetItemResponse.builder().build());

        assertThat(testRepository.get(testShipmentRef)).isEmpty();
    }

    /** Checks that duplicate detection queries the correct index and value. */
    @Test
    void manifestExistsQueriesManifestIndexAndReturnsTrue() {
        when(testDynamo.query(any(QueryRequest.class))).thenReturn(QueryResponse.builder().count(1).build());

        assertThat(testRepository.manifestExists(testManifestNo)).isTrue();

        ArgumentCaptor<QueryRequest> testRequest = ArgumentCaptor.forClass(QueryRequest.class);

        verify(testDynamo).query(testRequest.capture());
        assertThat(testRequest.getValue().tableName()).isEqualTo(testTable);
        assertThat(testRequest.getValue().indexName()).isEqualTo("manifest-index");
        assertThat(testRequest.getValue().keyConditionExpression()).isEqualTo("manifestNo = :m");
        assertThat(testRequest.getValue().expressionAttributeValues()).isEqualTo(Map.of(":m", AttributeValue.fromS(testManifestNo)));
        assertThat(testRequest.getValue().limit()).isEqualTo(1);
    }

    /** Checks that zero matches means the manifest has not been registered. */
    @Test
    void manifestExistsReturnsFalseWhenNoMatchingManifest() {
        when(testDynamo.query(any(QueryRequest.class))).thenReturn(QueryResponse.builder().count(0).build());

        assertThat(testRepository.manifestExists(testManifestNo)).isFalse();
    }

    /**
     * Supplies two pages and checks that both are consumed in order.
     * Also checks that the request asks DynamoDB for ascending dispatch dates */
    @Test
    void listByCarrierReadsPageAndRequestsInAscendingOrder() {
        String secondShipmentRef = "1f2e3d4c-5b6a-4789-8abc-def012345677";

        // put one shipment on each page so reading only first page would fail
        QueryResponse firstPage = QueryResponse.builder().items(List.of(testAttributes(testShipmentRef, "2026-11-20")))
                .build();

        QueryResponse secondPage = QueryResponse.builder().items(List.of(testAttributes(secondShipmentRef, "2026-11-21")))
                .build();

        when(testDynamo.queryPaginator(any(QueryRequest.class))).thenReturn(testPages);
        when(testPages.iterator()).thenReturn(List.of(firstPage, secondPage).iterator());

        List<ShipmentItem> testResult = testRepository.listByCarrier(testCarrierId);

        assertThat(testResult).containsExactly(
                testShipment(testShipmentRef, "2026-11-20"),
                testShipment(secondShipmentRef, "2026-11-21"));

        ArgumentCaptor<QueryRequest> testRequest = ArgumentCaptor.forClass(QueryRequest.class);

        verify(testDynamo).queryPaginator(testRequest.capture());
        assertThat(testRequest.getValue().tableName()).isEqualTo(testTable);
        assertThat(testRequest.getValue().indexName()).isEqualTo("carrier-dispatch-index");
        assertThat(testRequest.getValue().keyConditionExpression()).isEqualTo("carrierId = :c");
        assertThat(testRequest.getValue().expressionAttributeValues()).isEqualTo(
                Map.of(":c", AttributeValue.fromS(testCarrierId)));
        assertThat(testRequest.getValue().scanIndexForward()).isTrue();
    }

    /** Checks that an empty query result becomes an empty shipment list. */
    @Test
    void ListByCarrierReturnsEmptyWhenNoMatchingShipment() {
        QueryResponse emptyPage = QueryResponse.builder().build();

        when(testDynamo.queryPaginator(any(QueryRequest.class))).thenReturn(testPages);
        when(testPages.iterator()).thenReturn(List.of(emptyPage).iterator());

        assertThat(testRepository.listByCarrier(testCarrierId)).isEmpty();
    }

    /** Checks that deletion uses the configured table and shipment reference. */
    @Test
    void removeUsesConfiguredTableAndKey() {
        testRepository.remove(testShipmentRef);

        ArgumentCaptor<DeleteItemRequest> testRequest = ArgumentCaptor.forClass(DeleteItemRequest.class);

        verify(testDynamo).deleteItem(testRequest.capture());

        assertThat(testRequest.getValue().tableName()).isEqualTo(testTable);
        assertThat(testRequest.getValue().key()).isEqualTo(Map.of("shipmentRef", AttributeValue.fromS(testShipmentRef)));
    }

}
