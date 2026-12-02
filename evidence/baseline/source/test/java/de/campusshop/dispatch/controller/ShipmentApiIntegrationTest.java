package de.campusshop.dispatch.controller;

import com.fasterxml.jackson.databind.ObjectMapper;
import de.campusshop.dispatch.dto.ShipmentRecord;
import de.campusshop.dispatch.model.ShipmentItem;
import de.campusshop.dispatch.repository.ManifestArchive;
import de.campusshop.dispatch.repository.ShipmentRepository;
import jdk.jfr.Registered;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * Exercises the API through MockMvc with the inmemory profile and
 * simulated tariffs. Covers registration, reads, deletion, validation
 * failures and duplicate rejection without requiring Docker.
 */
@SpringBootTest(properties = "tariff-service.mode=simulation")
@ActiveProfiles("inmemory")
@AutoConfigureMockMvc
class ShipmentApiIntegrationTest {

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ShipmentRepository shipmentRepository;

    @Autowired
    private ManifestArchive  manifestArchive;

    /** Checks that the health endpoint responds successfully. */
    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
    }

    /**
     * Registers a manifest, checks the stored data and read endpoints,
     * then checks deletion and the subsequent 404 response. */
    @Test
    void registerReadListAndDelete() throws Exception {
        String testManifestNo = "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8";
        String testCarrierId = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";

        // unknown field (originWarehouse) must show in archived raw request
        String testValidJson = """
            {
             "manifestNo": "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
             "carrier": {
               "carrierId": "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
               "name": "Campus Couriers",
               "contactEmail": "ops@campus-couriers.example"
             },
             "dispatchDate": "2026-11-20",
             "parcels": [
               { "tariffCode": "TRF-1", "weightKg": 2.5 },
               { "tariffCode": "TRF-2", "weightKg": 0.8 }
             ],
             "carrierInternalNotes": "must be preserved in the archived manifest"
            }
            """;

        byte[] rawManifest = testValidJson.getBytes(StandardCharsets.UTF_8);

        // we register through the controller and use its response
        String testResponseJson = mvc.perform(post("/dispatch/manifests").contentType(MediaType.APPLICATION_JSON).content(rawManifest))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.manifestNo").value(testManifestNo))
                .andExpect(jsonPath("$.carrierId").value(testCarrierId))
                .andExpect(jsonPath("$.state").value("REGISTERED"))
                .andExpect(jsonPath("$.parcelCount").value(2))
                .andExpect(jsonPath("$.totalCharge").value(16.99))
                .andExpect(jsonPath("$.parcels[0].rating").value("RATED"))
                .andExpect(jsonPath("$.parcels[0].charge").value(8.25))
                .andExpect(jsonPath("$.parcels[1].rating").value("RATED"))
                .andExpect(jsonPath("$.parcels[1].charge").value(8.74))
                .andReturn()
                .getResponse()
                .getContentAsString();

        ShipmentRecord registered = objectMapper.readValue(testResponseJson, ShipmentRecord.class);

        String testShipmentRef = registered.shipmentRef();
        String testManifestKey = "manifests/" + testCarrierId + "/" + testShipmentRef + ".json";

        assertThat(testShipmentRef).isNotBlank();
        assertThat(registered.manifestKey()).isEqualTo(testManifestKey);

        // check that shipment item and raw manifest are stored
        ShipmentItem stored = shipmentRepository.get(testShipmentRef).orElseThrow();

        assertThat(stored.shipmentRef()).isEqualTo(testShipmentRef);
        assertThat(stored.manifestNo()).isEqualTo(testManifestNo);
        assertThat(stored.carrierId()).isEqualTo(testCarrierId);
        assertThat(stored.parcelCount()).isEqualTo(2);
        assertThat(stored.totalCharge()).isEqualByComparingTo(new BigDecimal("16.99"));
        assertThat(manifestArchive.fetch(testManifestKey).orElseThrow()).isEqualTo(rawManifest);

        // read stored shipment summary
        mvc.perform(get("/shipments/{shipmentRef}", testShipmentRef))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.shipmentRef").value(testShipmentRef))
                .andExpect(jsonPath("$.manifestKey").value(testManifestKey))
                .andExpect(jsonPath("$.totalCharge").value(16.99));

        // read exact original bytes (with unknown field)
        mvc.perform(get("/shipments/{shipmentRef}/manifest", testShipmentRef))
                .andExpect(status().isOk())
                .andExpect(content().bytes(rawManifest));

        // carrier has one shipment
        mvc.perform(get("/carriers/{carrierId}/shipments", testCarrierId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$.[0].shipmentRef").value(testShipmentRef));

        // delete both stored objects
        mvc.perform(delete("/shipments/{shipmentRef}", testShipmentRef))
                .andExpect(status().isNoContent());

        assertThat(shipmentRepository.get(testShipmentRef)).isEmpty();
        assertThat(manifestArchive.fetch(testManifestKey)).isEmpty();

        mvc.perform(get("/shipments/{shipmentRef}", testShipmentRef))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errorCode").value("SHIPMENT_NOT_FOUND"));

    }

    /**
     * Checks missing carrier ID, invalid email, empty parcels, zero weight and negative weight */
    @Test
    void invalidManifestsAreRejected() throws Exception {
        String testManifestNo = "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8";
        String testCarrierId = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";

        // each request will have one field that is invalid
        String missingCarrierId = """
                {
                 "manifestNo": "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
                 "carrier": {
                   "name": "Campus Couriers",
                   "contactEmail": "ops@campus-couriers.example"
                 },
                 "dispatchDate": "2026-11-20",
                 "originWarehouse": "EDI-01",
                 "parcels": [
                   { "tariffCode": "TRF-1", "weightKg": 2.5 }
                 ]
                }
                """;

        String invalidContactEmail = """
                {
                 "manifestNo": "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
                 "carrier": {
                   "carrierId": "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
                   "name": "Campus Couriers",
                   "contactEmail": "not-valid-email"
                 },
                 "dispatchDate": "2026-11-20",
                 "originWarehouse": "EDI-01",
                 "parcels": [
                   { "tariffCode": "TRF-1", "weightKg": 2.5 }
                 ]
                }
                """;

        String noParcels = """
                {
                 "manifestNo": "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8",
                 "carrier": {
                   "carrierId": "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b",
                   "name": "Campus Couriers",
                   "contactEmail": "ops@campus-couriers.example"
                 },
                 "dispatchDate": "2026-11-20",
                 "originWarehouse": "EDI-01",
                 "parcels": []
                }
                """;

            String noWeight = """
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
                       { "tariffCode": "TRF-1", "weightKg": 0 }
                     ]
                    }
                    """;

        String negativeWeight = """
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
                       { "tariffCode": "TRF-1", "weightKg": -1 }
                     ]
                    }
                    """;

        String[] testInvalidManifests = {
                missingCarrierId,
                invalidContactEmail,
                noParcels,
                noWeight,
                negativeWeight
        };

        for (String invalidManifest : testInvalidManifests) {
            mvc.perform(post("/dispatch/manifests")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(invalidManifest))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errorCode")
                            .value("VALIDATION_FAILED"))
                    .andExpect(jsonPath("$.path")
                            .value("/dispatch/manifests"));

            // no shipment item to be created for rejected requests
            assertThat(shipmentRepository.manifestExists(testManifestNo)).isFalse();
            assertThat(shipmentRepository.listByCarrier(testCarrierId)).isEmpty();
        }
    }

    // Above duplicateManifestIsAConflict:
    /**
     * Registers a manifest twice and checks that the second request returns 409 while preserving
     * the original summary and archive. */
    @Test
    void duplicateManifestIsAConflict() throws Exception {

        // different identifiers so it's different of the other tests
        String testManifestNo = "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f7";
        String testCarrierId = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6a";

        String testValidJson = """
        {
            "manifestNo": "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f7",
                "carrier": {
            "carrierId": "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6a",
                    "name": "Campus Couriers",
                    "contactEmail": "ops@campus-couriers.example"
        },
            "dispatchDate": "2026-11-20",
                "originWarehouse": "EDI-01",
                "parcels": [
            { "tariffCode": "TRF-1", "weightKg": 2.5 }
             ],
            "carrierInternalNotes": "must be preserved in the archived manifest"
        }
        """;

        byte[] rawManifest = testValidJson.getBytes(StandardCharsets.UTF_8);

        // first registration succeeds
        String testResponseJson = mvc.perform(post("/dispatch/manifests")
                .contentType(MediaType.APPLICATION_JSON)
                .content(rawManifest))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.manifestNo").value(testManifestNo))
                .andReturn()
                .getResponse()
                .getContentAsString();

        ShipmentRecord registered = objectMapper.readValue(testResponseJson, ShipmentRecord.class);

        String testShipmentRef = registered.shipmentRef();
        String testManifestKey = registered.manifestKey();

        ShipmentItem originalItem = shipmentRepository.get(testShipmentRef).orElseThrow();

        // same manifest again needs to fail
        mvc.perform(post("/dispatch/manifests")
                .contentType(MediaType.APPLICATION_JSON)
                .content(rawManifest))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("DUPLICATE_MANIFEST"))
                .andExpect(jsonPath("$.path").value("/dispatch/manifests"));

        // original shipment and raw manifest need to not be touched
        assertThat(shipmentRepository.get(testShipmentRef).orElseThrow()).isEqualTo(originalItem);
        assertThat(manifestArchive.fetch(testManifestKey).orElseThrow()).isEqualTo(rawManifest);

        mvc.perform(get("/carriers/{carrierId}/shipments", testCarrierId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$.[0].shipmentRef").value(testShipmentRef));

        // remove successfull first registration after checking duplicate
        mvc.perform(delete("/shipments/{shipmentRef}", testShipmentRef))
                .andExpect(status().isNoContent());

    }
}
