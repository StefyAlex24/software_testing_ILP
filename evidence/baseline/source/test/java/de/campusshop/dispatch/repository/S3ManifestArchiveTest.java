package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import de.campusshop.dispatch.mapper.ManifestMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.nio.charset.StandardCharsets;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Checks S3 request construction and response handling with a mocked client.
 * These tests do not contact S3; the LocalStack integration test checks
 * actual storage and retrieval.
 */
@ExtendWith(MockitoExtension.class)
public class S3ManifestArchiveTest {

    @Mock
    private S3Client testS3Client;
    private S3ManifestArchive testArchive;

    private final String testBucket = "test-bucket";
    private final String testShipmentRef = "1f2e3d4c-5b6a-4789-8abc-def012345678";
    private final String testManifestNo = "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8";
    private final String testCarrierId = "9c8b7a65-4d3e-4f21-9a0b-1c2d3e4f5a6b";
    private final String testManifestKey = "manifests/" + testCarrierId + "/" + testShipmentRef + ".json";

    private final byte[] testRawManifest = """
            {
              "manifestNo": "4b1d2c3e-5f60-4a71-8b92-a3b4c5d6e7f8"
              "carrierInternalNotes": "preserve field"
            }
            """.getBytes(StandardCharsets.UTF_8);

    // only archive bucket is needed by this repository
    @BeforeEach
    void setUp() {
        DispatchProperties testProperties = new DispatchProperties(
                new DispatchProperties.Archive(testBucket),
                null,
                null);

        testArchive = new S3ManifestArchive(testS3Client, testProperties);
    }

    /** Checks the upload request's bucket, key and JSON content type. */
    @Test
    void archiveUsesConfiguredBucketKeyAndJsonContent() {
        testArchive.archive(testManifestKey, testRawManifest);

        ArgumentCaptor<PutObjectRequest> testRequest = ArgumentCaptor.forClass(PutObjectRequest.class);

        verify(testS3Client).putObject(testRequest.capture(), any(RequestBody.class));
        assertThat(testRequest.getValue().bucket()).isEqualTo(testBucket);
        assertThat(testRequest.getValue().key()).isEqualTo(testManifestKey);
        assertThat(testRequest.getValue().contentType()).isEqualTo("application/json");
    }

    /** Checks that returned bytes and the lookup bucket and key are correct. */
    @Test
    void fetchReturnsStoredBytes() {
        when (testS3Client.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenReturn(ResponseBytes.fromByteArray(
                        GetObjectResponse.builder().build(),
                        testRawManifest));

        Optional<byte[]> testResult = testArchive.fetch(testManifestKey);

        assertThat(testResult).isPresent();
        assertThat(testResult.orElseThrow()).isEqualTo(testRawManifest);

        ArgumentCaptor<GetObjectRequest> testRequest = ArgumentCaptor.forClass(GetObjectRequest.class);

        verify(testS3Client).getObjectAsBytes(testRequest.capture());
        assertThat(testRequest.getValue().bucket()).isEqualTo(testBucket);
        assertThat(testRequest.getValue().key()).isEqualTo(testManifestKey);
    }

    /** Checks that a missing S3 key is represented by an empty Optional. */
    @Test
    void fetchReturnsEmptyWhenNoObjectFound() {
        when (testS3Client.getObjectAsBytes(any(GetObjectRequest.class)))
                .thenThrow(NoSuchKeyException.builder().message("Manifest not found").build());

        Optional<byte[]> testResult = testArchive.fetch(testManifestKey);
        assertThat(testResult).isEmpty();
    }

    /** Checks that deletion targets the configured bucket and supplied key. */
    @Test
    void removeUsesConfiguredBucketKeyAndKey() {
        testArchive.remove(testManifestKey);

        ArgumentCaptor<DeleteObjectRequest> testRequest = ArgumentCaptor.forClass(DeleteObjectRequest.class);

        verify(testS3Client).deleteObject(testRequest.capture());
        assertThat(testRequest.getValue().bucket()).isEqualTo(testBucket);
        assertThat(testRequest.getValue().key()).isEqualTo(testManifestKey);
    }

}
