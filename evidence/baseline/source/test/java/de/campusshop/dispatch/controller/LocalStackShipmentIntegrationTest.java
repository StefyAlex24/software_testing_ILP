package de.campusshop.dispatch.controller;


import com.fasterxml.jackson.databind.ObjectMapper;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.model.ShipmentState;
import de.campusshop.dispatch.repository.DynamoShipmentRepository;
import de.campusshop.dispatch.repository.S3ManifestArchive;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Exercises registration and retrieval through MockMvc using the real
 * S3 and DynamoDB repositories against LocalStack.
 * Requires the supplied LocalStack and aws-init Compose services.
 * Tariffs are simulated so the test does not call the external tariff service.
 */
@SpringBootTest(properties = {
        "tariff-service.mode=simulation",
        "dispatch.aws.endpoint=http://localhost:4566",
        "dispatch.aws.region=eu-central-1",
        "dispatch.aws.access-key=test",
        "dispatch.aws.secret-key=test",
        "dispatch.archive.bucket=campusshop-dispatch-manifests",
        "dispatch.shipments.table=campusshop-shipments"
})

// this profile doesn't activate the in-memory repository repacements
@ActiveProfiles("localstack")
@AutoConfigureMockMvc
public class LocalStackShipmentIntegrationTest {
    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private DynamoShipmentRepository shipmentRepository;

    @Autowired
    private S3ManifestArchive manifestArchive;

    /** Checks registration, stored attributes, exact archived bytes, reads,
     * index lookups, duplicate rejection and deletion against LocalStack. */
    @Test
    void registerRetrieveAndDeleteOnLocalStack() throws Exception {
        // unique identifiers allow test to run separately
        String testManifestNo = UUID.randomUUID().toString();
        String testCarrierId = UUID.randomUUID().toString();

        String testValidJson = """
                {
                  "manifestNo": "MANIFEST_NUMBER",
                  "carrier": {
                    "carrierId": "CARRIER_ID",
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
                """;

        testValidJson = testValidJson.replace("MANIFEST_NUMBER", testManifestNo).replace("CARRIER_ID", testCarrierId);

        byte[] rawManifest = testValidJson.getBytes(StandardCharsets.UTF_8);

        String testResponseJson = mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(rawManifest))
                .andExpect(status().isCreated())
                .andReturn()
                .getResponse()
                .getContentAsString();

        ShipmentRecord registered = objectMapper.readValue(testResponseJson, ShipmentRecord.class);

        String shipmentRef = registered.shipmentRef();
        String manifestKey = "manifests/" + testCarrierId + "/" + shipmentRef + ".json";

        try {
            assertThat(registered.manifestKey()).isEqualTo(manifestKey);
            assertThat(registered.totalCharge()).isEqualByComparingTo("16.99");

            // read actual item from LocalStack DynamoDB
            ShipmentItem stored = shipmentRepository.get(shipmentRef).orElseThrow();

            assertThat(stored.shipmentRef()).isEqualTo(shipmentRef);
            assertThat(stored.manifestNo()).isEqualTo(testManifestNo);
            assertThat(stored.carrierId()).isEqualTo(testCarrierId);
            assertThat(stored.dispatchDate()).isEqualTo(LocalDate.parse("2026-11-20"));
            assertThat(stored.registeredAt()).isEqualTo(registered.registeredAt());
            assertThat(stored.state()).isEqualTo(ShipmentState.REGISTERED);
            assertThat(stored.parcelCount()).isEqualByComparingTo(2);
            assertThat(stored.totalCharge()).isEqualByComparingTo("16.99");
            assertThat(stored.manifestKey()).isEqualTo(manifestKey);

            // read actual s3, comparing every byter
            assertThat(manifestArchive.fetch(manifestKey).orElseThrow()).isEqualTo(rawManifest);

            mvc.perform(get("/shipments/{shipmentRef}", shipmentRef))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.shipmentRef").value(shipmentRef))
                    .andExpect(jsonPath("$.totalCharge").value("16.99"));

            mvc.perform(get("/shipments/{shipmentRef}/manifest", shipmentRef))
                    .andExpect(status().isOk())
                    .andExpect(content().bytes(rawManifest));

            // test the carrier-dispatch-index
            mvc.perform(get("/carriers/{carrierId}/shipments", testCarrierId))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.length()").value(1))
                    .andExpect(jsonPath("$[0].shipmentRef").value(shipmentRef));

            // test the manifest-index through duplicate detection.
            mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(rawManifest))
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.errorCode").value("DUPLICATE_MANIFEST"));

            // rejected duplicate must unalter original data
            assertThat(shipmentRepository.get(shipmentRef).orElseThrow()).isEqualTo(stored);
            assertThat(manifestArchive.fetch(manifestKey).orElseThrow()).isEqualTo(rawManifest);

            mvc.perform(delete("/shipments/{shipmentRef}", shipmentRef))
                    .andExpect(status().isNoContent());

            assertThat(shipmentRepository.get(shipmentRef)).isEmpty();
            assertThat(manifestArchive.fetch(manifestKey)).isEmpty();

            mvc.perform(get("/shipments/{shipmentRef}", shipmentRef))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));
        } finally {
            // clean up this shipment if an assertion fails as we would normally
            try {
                manifestArchive.remove(manifestKey);
            } finally {
                shipmentRepository.remove(shipmentRef);
            }
        }
    }
}
