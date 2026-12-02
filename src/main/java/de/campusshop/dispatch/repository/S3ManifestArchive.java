package de.campusshop.dispatch.repository;

import de.campusshop.dispatch.config.DispatchProperties;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Repository;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.*;

import java.util.Optional;

/**
 * S3 implementation of {@link ManifestArchive}. The bucket is pre-created by the environment; never
 * create it here.
 * Stores original manifest in S3, as required by CW2 section 4.1. Uses injected client and configured
 * bucket. Bucket already created before app starts. This is selected when inmemory profile is not
 * active.
 */
@Repository
@Profile("!inmemory")
public class S3ManifestArchive implements ManifestArchive {

    private final S3Client s3;
    private final String bucket;

    public S3ManifestArchive(S3Client s3, DispatchProperties properties) {
        this.s3 = s3;
        this.bucket = properties.archive().bucket();
    }

    /** PutObject: the exact bytes, content type application/json. */
    @Override
    public void archive(String manifestKey, byte[] manifest) {
        // service already built key so passes bytes straight to S3 so formatting and fields outside DTO are preserved
        s3.putObject(
                PutObjectRequest.builder().bucket(bucket).key(manifestKey).contentType("application/json").build(),
                RequestBody.fromBytes(manifest));
    }

    /** GetObject: Reads the stored bytes, or returns empty when the key does not exist. */
    @Override
    public Optional<byte[]> fetch(String manifestKey) {
        try {
            ResponseBytes<GetObjectResponse> bytes = s3.getObjectAsBytes(
                    GetObjectRequest.builder().bucket(bucket).key(manifestKey).build());

            return Optional.of(bytes.asByteArray());
        } catch (NoSuchKeyException e) {
            return Optional.empty();
        }
    }

    /** Deletes the object for shipment deletion or failed registration cleanup */
    @Override
    public void remove(String manifestKey) {
        s3.deleteObject(DeleteObjectRequest.builder().bucket(bucket).key(manifestKey).build());
    }
}
