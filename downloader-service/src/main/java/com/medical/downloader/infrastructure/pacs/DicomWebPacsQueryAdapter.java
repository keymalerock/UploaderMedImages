package com.medical.downloader.infrastructure.pacs;

import static com.medical.common.util.LogSanitizer.sanitizeForLog;

import com.medical.common.domain.exception.PacsException;
import com.medical.common.domain.exception.PacsException.ErrorType;
import com.medical.downloader.domain.port.PacsQueryPort;
import com.medical.downloader.infrastructure.resilience.PacsCircuitBreaker;
import io.netty.channel.ChannelOption;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

@Component
@ConditionalOnExpression("'${pacs.dicomweb.retrieval-protocol:WADO_RS}' != 'DIMSE'")
public class DicomWebPacsQueryAdapter implements PacsQueryPort {

    private static final Logger log = LoggerFactory.getLogger(DicomWebPacsQueryAdapter.class);

    private static final String TAG_STUDY_UID = "0020000D";
    private static final String TAG_SERIES_UID = "0020000E";
    private static final String TAG_INSTANCE_UID = "00080018";

    private final WebClient dicomWebClient;
    private final WebClient wadoUriClient;
    private final PacsProperties props;
    private final PacsCircuitBreaker circuitBreaker;

    public DicomWebPacsQueryAdapter(PacsProperties props, PacsCircuitBreaker circuitBreaker) {
        this.props = props;
        this.circuitBreaker = circuitBreaker;

        HttpClient httpClient = HttpClient.create()
                .option(ChannelOption.CONNECT_TIMEOUT_MILLIS,
                        Math.toIntExact((long) props.getConnectionTimeoutSeconds() * 1000))
                .responseTimeout(Duration.ofSeconds(props.getResponseTimeoutSeconds()))
                .compress(true);

        ReactorClientHttpConnector connector = new ReactorClientHttpConnector(httpClient);

        this.dicomWebClient = WebClient.builder()
                .baseUrl(props.getBaseUrl())
                .clientConnector(connector)
                .codecs(c -> c.defaultCodecs().maxInMemorySize(props.getMaxInMemorySize()))
                .build();

        if (props.getRetrievalProtocol() == PacsProperties.RetrievalProtocol.WADO_URI) {
            this.wadoUriClient = WebClient.builder()
                    .baseUrl(props.getWadoUriBaseUrl())
                    .clientConnector(connector)
                    .codecs(c -> c.defaultCodecs().maxInMemorySize(props.getMaxInMemorySize()))
                    .build();
        } else {
            this.wadoUriClient = null;
        }

        log.info("DICOMweb PACS adapter initialized: baseUrl={}, protocol={}, timeout={}s, maxMemory={}MB",
                props.getBaseUrl(), props.getRetrievalProtocol(),
                props.getResponseTimeoutSeconds(), props.getMaxInMemorySize() / (1024 * 1024));
    }

    /** QIDO-RS page size — DCM4CHEE caps responses at 1000 by default regardless of limit */
    private static final int QIDO_PAGE_SIZE = 1000;

    @Override
    public Mono<List<DicomInstanceRef>> listStudyInstances(String studyInstanceUid) {
        log.info("QIDO-RS listing instances for study: {}", sanitizeForLog(studyInstanceUid));

        return fetchInstancePage(studyInstanceUid, 0, new java.util.ArrayList<>())
                .transformDeferred(circuitBreaker.applyDicomWebCircuitBreakerMono())
                .doOnNext(list -> log.info("Found {} instances in study {} (paginated)",
                        list.size(), sanitizeForLog(studyInstanceUid)))
                .onErrorMap(io.netty.channel.ConnectTimeoutException.class, e ->
                        new PacsException(ErrorType.UNAVAILABLE, "PACS connection timeout: " + e.getMessage(), e))
                .onErrorMap(io.netty.handler.timeout.ReadTimeoutException.class, e ->
                        new PacsException(ErrorType.TIMEOUT, "PACS read timeout", e))
                .onErrorMap(java.net.ConnectException.class, e ->
                        new PacsException(ErrorType.UNAVAILABLE, "Cannot connect to PACS: " + e.getMessage(), e))
                .onErrorMap(e -> !(e instanceof PacsException), e ->
                        new PacsException(ErrorType.PROTOCOL_ERROR, "PACS query failed: " + e.getMessage(), e));
    }

    private Mono<List<DicomInstanceRef>> fetchInstancePage(String studyInstanceUid, int offset,
                                                           List<DicomInstanceRef> accumulated) {
        log.debug("QIDO-RS page request: study={}, offset={}, accumulated={}",
                sanitizeForLog(studyInstanceUid), offset, accumulated.size());

        return dicomWebClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/studies/{studyUid}/instances")
                        .queryParam("limit", QIDO_PAGE_SIZE)
                        .queryParam("offset", offset)
                        .build(studyInstanceUid))
                .accept(MediaType.APPLICATION_JSON)
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, response -> {
                    if (response.statusCode().value() == 404) {
                        if (offset > 0) {
                            return Mono.empty();
                        }
                        return Mono.error(new PacsException(ErrorType.STUDY_NOT_FOUND,
                                "Study not found in PACS: " + sanitizeForLog(studyInstanceUid)));
                    }
                    return response.bodyToMono(String.class)
                            .defaultIfEmpty("No details")
                            .flatMap(body -> Mono.error(new PacsException(ErrorType.PROTOCOL_ERROR,
                                    "PACS returned HTTP " + response.statusCode().value() + ": " + body)));
                })
                .onStatus(HttpStatusCode::is5xxServerError, response ->
                        response.bodyToMono(String.class)
                                .defaultIfEmpty("No details")
                                .flatMap(body -> Mono.error(new PacsException(ErrorType.UNAVAILABLE,
                                        "PACS server error (HTTP " + response.statusCode().value() + "): " + body))))
                .bodyToFlux(Map.class)
                .map(this::parseInstanceRef)
                .collectList()
                .flatMap(page -> {
                    accumulated.addAll(page);
                    log.debug("QIDO-RS page returned {} instances (total accumulated: {})",
                            page.size(), accumulated.size());
                    if (page.size() < QIDO_PAGE_SIZE) {
                        return Mono.just(accumulated);
                    }
                    return fetchInstancePage(studyInstanceUid, offset + page.size(), accumulated);
                });
    }

    @Override
    public Flux<byte[]> retrieveInstance(String studyUid, String seriesUid, String instanceUid) {
        Flux<byte[]> result;
        if (props.getRetrievalProtocol() == PacsProperties.RetrievalProtocol.WADO_URI) {
            result = retrieveViaWadoUri(studyUid, seriesUid, instanceUid);
        } else {
            result = retrieveViaWadoRs(studyUid, seriesUid, instanceUid);
        }
        return result.transformDeferred(circuitBreaker.applyDicomWebCircuitBreaker());
    }

    private Flux<byte[]> retrieveViaWadoRs(String studyUid, String seriesUid, String instanceUid) {
        log.debug("WADO-RS retrieving instance: study={}, series={}, instance={}",
                sanitizeForLog(studyUid), sanitizeForLog(seriesUid), sanitizeForLog(instanceUid));

        return dicomWebClient.get()
                .uri("/studies/{studyUid}/series/{seriesUid}/instances/{instanceUid}",
                        studyUid, seriesUid, instanceUid)
                .accept(MediaType.parseMediaType("application/dicom"),
                        MediaType.parseMediaType("multipart/related; type=\"application/dicom\""),
                        MediaType.APPLICATION_OCTET_STREAM)
                .exchangeToFlux(response -> {
                    if (response.statusCode().is4xxClientError()) {
                        return Flux.error(new PacsException(ErrorType.STUDY_NOT_FOUND,
                                "Instance not found in PACS: " + instanceUid));
                    }
                    if (response.statusCode().isError()) {
                        return Flux.error(new PacsException(ErrorType.UNAVAILABLE,
                                "PACS error retrieving instance: HTTP " + response.statusCode().value()));
                    }

                    MediaType contentType = response.headers().contentType().orElse(MediaType.APPLICATION_OCTET_STREAM);

                    if (contentType.toString().contains("multipart/related")) {
                        String boundary = extractBoundary(contentType.toString());
                        return response.bodyToMono(byte[].class)
                                .map(body -> {
                                    byte[] part = extractFirstPartFromMultipart(body, boundary);
                                    log.debug("Extracted DICOM part from multipart: size={} bytes", part.length);
                                    return part;
                                })
                                .flatMapMany(Flux::just);
                    }

                    return response.bodyToFlux(DataBuffer.class).map(this::dataBufferToBytes);
                })
                .switchIfEmpty(Flux.error(new PacsException(ErrorType.PROTOCOL_ERROR,
                        "WADO-RS returned empty response for instance: " + instanceUid)))
                .onErrorMap(e -> !(e instanceof PacsException), e ->
                        new PacsException(ErrorType.PROTOCOL_ERROR,
                                "Failed to retrieve instance " + instanceUid + ": " + e.getMessage(), e));
    }

    private Flux<byte[]> retrieveViaWadoUri(String studyUid, String seriesUid, String instanceUid) {
        log.debug("WADO-URI retrieving instance: study={}, series={}, instance={}",
                sanitizeForLog(studyUid), sanitizeForLog(seriesUid), sanitizeForLog(instanceUid));

        WebClient client = wadoUriClient != null ? wadoUriClient : dicomWebClient;

        return client.get()
                .uri(uriBuilder -> uriBuilder
                        .queryParam("requestType", "WADO")
                        .queryParam("studyUID", studyUid)
                        .queryParam("seriesUID", seriesUid)
                        .queryParam("objectUID", instanceUid)
                        .queryParam("contentType", "application/dicom")
                        .build())
                .retrieve()
                .onStatus(HttpStatusCode::is4xxClientError, response ->
                        Mono.error(new PacsException(ErrorType.STUDY_NOT_FOUND,
                                "Instance not found in PACS (WADO-URI): " + instanceUid)))
                .onStatus(HttpStatusCode::is5xxServerError, response ->
                        Mono.error(new PacsException(ErrorType.UNAVAILABLE,
                                "PACS error retrieving instance (WADO-URI): HTTP " + response.statusCode().value())))
                .bodyToFlux(DataBuffer.class)
                .map(this::dataBufferToBytes)
                .switchIfEmpty(Flux.error(new PacsException(ErrorType.PROTOCOL_ERROR,
                        "WADO-URI returned empty response for instance: " + instanceUid)))
                .onErrorMap(e -> !(e instanceof PacsException), e ->
                        new PacsException(ErrorType.PROTOCOL_ERROR,
                                "Failed to retrieve instance via WADO-URI " + instanceUid + ": " + e.getMessage(), e));
    }

    private byte[] dataBufferToBytes(DataBuffer db) {
        try {
            byte[] bytes = new byte[db.readableByteCount()];
            db.read(bytes);
            return bytes;
        } finally {
            DataBufferUtils.release(db);
        }
    }

    @SuppressWarnings("unchecked")
    private DicomInstanceRef parseInstanceRef(Map<?, ?> dicomJson) {
        String studyUid = extractTagValue((Map<String, Object>) dicomJson, TAG_STUDY_UID);
        String seriesUid = extractTagValue((Map<String, Object>) dicomJson, TAG_SERIES_UID);
        String instanceUid = extractTagValue((Map<String, Object>) dicomJson, TAG_INSTANCE_UID);

        if (studyUid == null || seriesUid == null || instanceUid == null) {
            log.warn("PACS returned instance with missing UIDs: study={}, series={}, instance={}",
                    studyUid, seriesUid, instanceUid);
            throw new PacsException(ErrorType.PROTOCOL_ERROR,
                    "PACS returned DICOM JSON with missing UID tags");
        }

        return new DicomInstanceRef(studyUid, seriesUid, instanceUid);
    }

    @SuppressWarnings("unchecked")
    private String extractTagValue(Map<String, Object> dicomJson, String tag) {
        Map<String, Object> tagData = (Map<String, Object>) dicomJson.get(tag);
        if (tagData != null) {
            Object rawValues = tagData.get("Value");
            if (rawValues instanceof List<?> values && !values.isEmpty()) {
                Object first = values.get(0);
                return first != null ? first.toString() : null;
            }
        }
        return null;
    }

    private String extractBoundary(String contentType) {
        for (String param : contentType.split(";")) {
            String trimmed = param.trim();
            if (trimmed.toLowerCase().startsWith("boundary=")) {
                String boundary = trimmed.substring("boundary=".length()).trim();
                if (boundary.startsWith("\"") && boundary.endsWith("\"")) {
                    boundary = boundary.substring(1, boundary.length() - 1);
                }
                return boundary;
            }
        }
        throw new PacsException(ErrorType.PROTOCOL_ERROR,
                "Missing boundary in multipart/related Content-Type: " + contentType);
    }

    private byte[] extractFirstPartFromMultipart(byte[] body, String boundary) {
        try {
            byte[] boundaryBytes = ("--" + boundary).getBytes();
            int firstBoundary = indexOf(body, boundaryBytes, 0);
            if (firstBoundary < 0) {
                throw new PacsException(ErrorType.PROTOCOL_ERROR,
                        "Could not find boundary in multipart response");
            }

            int partStart = indexOf(body, new byte[]{'\r', '\n'}, firstBoundary);
            if (partStart < 0) {
                partStart = indexOf(body, new byte[]{'\n'}, firstBoundary);
            }
            if (partStart < 0) {
                throw new PacsException(ErrorType.PROTOCOL_ERROR,
                        "Malformed multipart: no line break after boundary");
            }
            partStart += (body[partStart] == '\r' ? 2 : 1);

            int headerEnd = indexOf(body, new byte[]{'\r', '\n', '\r', '\n'}, partStart);
            int bodyStart;
            if (headerEnd >= 0) {
                bodyStart = headerEnd + 4;
            } else {
                headerEnd = indexOf(body, new byte[]{'\n', '\n'}, partStart);
                if (headerEnd < 0) {
                    throw new PacsException(ErrorType.PROTOCOL_ERROR,
                            "Malformed multipart: no header/body separator found");
                }
                bodyStart = headerEnd + 2;
            }

            int nextBoundary = indexOf(body, boundaryBytes, bodyStart);
            int bodyEnd;
            if (nextBoundary > 0) {
                bodyEnd = nextBoundary;
                if (bodyEnd >= 2 && body[bodyEnd - 2] == '\r' && body[bodyEnd - 1] == '\n') {
                    bodyEnd -= 2;
                } else if (bodyEnd >= 1 && body[bodyEnd - 1] == '\n') {
                    bodyEnd -= 1;
                }
            } else {
                bodyEnd = body.length;
            }

            return Arrays.copyOfRange(body, bodyStart, bodyEnd);

        } catch (PacsException e) {
            throw e;
        } catch (Exception e) {
            throw new PacsException(ErrorType.PROTOCOL_ERROR,
                    "Failed to parse multipart/related response: " + e.getMessage(), e);
        }
    }

    private static int indexOf(byte[] data, byte[] pattern, int fromIndex) {
        outer:
        for (int i = fromIndex; i <= data.length - pattern.length; i++) {
            for (int j = 0; j < pattern.length; j++) {
                if (data[i + j] != pattern[j]) {
                    continue outer;
                }
            }
            return i;
        }
        return -1;
    }

}
