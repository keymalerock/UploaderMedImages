package com.medical.downloader.domain.port;

import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;

/**
 * Port for querying a PACS server directly via standard DICOMweb protocols (QIDO-RS / WADO-RS).
 */
public interface PacsQueryPort {

    record DicomInstanceRef(String studyUid, String seriesUid, String instanceUid) {}

    /**
     * List all DICOM instances belonging to a study (QIDO-RS).
     */
    Mono<List<DicomInstanceRef>> listStudyInstances(String studyInstanceUid);

    /**
     * Retrieve a single DICOM instance as a stream of raw bytes (WADO-RS).
     */
    Flux<byte[]> retrieveInstance(String studyUid, String seriesUid, String instanceUid);
}
