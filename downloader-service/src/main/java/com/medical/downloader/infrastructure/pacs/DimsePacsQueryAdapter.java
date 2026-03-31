package com.medical.downloader.infrastructure.pacs;

import static com.medical.common.util.LogSanitizer.sanitizeForLog;

import com.medical.common.domain.exception.PacsException;
import com.medical.common.domain.exception.PacsException.ErrorType;
import com.medical.downloader.domain.port.PacsQueryPort;
import com.medical.downloader.infrastructure.resilience.PacsCircuitBreaker;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.net.ApplicationEntity;
import org.dcm4che3.net.Association;
import org.dcm4che3.net.Connection;
import org.dcm4che3.net.Device;
import org.dcm4che3.net.DimseRSPHandler;
import org.dcm4che3.net.IncompatibleConnectionException;
import org.dcm4che3.net.Status;
import org.dcm4che3.net.pdu.AAssociateRQ;
import org.dcm4che3.net.pdu.PresentationContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.OutputStream;
import org.dcm4che3.io.DicomOutputStream;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.ArrayList;
import java.util.concurrent.ScheduledExecutorService;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

@Component
@ConditionalOnProperty(name = "pacs.dicomweb.retrieval-protocol", havingValue = "DIMSE")
public class DimsePacsQueryAdapter implements PacsQueryPort {

    private static final Logger log = LoggerFactory.getLogger(DimsePacsQueryAdapter.class);

    private static final String[] FIND_TRANSFER_SYNTAXES = {
            UID.ImplicitVRLittleEndian,
            UID.ExplicitVRLittleEndian
    };

    private static final String[] STORAGE_TRANSFER_SYNTAXES = {
            UID.ImplicitVRLittleEndian,
            UID.ExplicitVRLittleEndian,
            UID.ExplicitVRBigEndian,
            UID.JPEGLosslessSV1,
            UID.JPEGLossless,
            UID.JPEG2000Lossless,
            UID.JPEG2000,
            UID.JPEGBaseline8Bit,
            UID.JPEGExtended12Bit,
            UID.RLELossless
    };

    private final PacsProperties props;
    private final Device device;
    private final ApplicationEntity localAe;
    private final Connection localConn;
    private final PacsCircuitBreaker circuitBreaker;

    private BlockingQueue<Association> associationPool;
    private Semaphore associationPermits;
    private ExecutorService deviceExecutor;
    private ScheduledExecutorService scheduledExecutor;

    public DimsePacsQueryAdapter(PacsProperties props, PacsCircuitBreaker circuitBreaker) {
        this.props = props;
        this.circuitBreaker = circuitBreaker;

        this.device = new Device("downloader-scu");
        this.localConn = new Connection();
        this.localConn.setReceivePDULength(Connection.DEF_MAX_PDU_LENGTH);
        this.localConn.setSendPDULength(Connection.DEF_MAX_PDU_LENGTH);
        this.localConn.setPackPDV(true);
        this.localConn.setConnectTimeout(Math.toIntExact((long) props.getConnectionTimeoutSeconds() * 1000));
        this.localConn.setRequestTimeout(Math.toIntExact((long) props.getResponseTimeoutSeconds() * 1000));

        this.localAe = new ApplicationEntity(props.getLocalAeTitle());
        this.localAe.setAssociationAcceptor(true);
        this.localAe.setAssociationInitiator(true);
        this.localAe.addConnection(localConn);

        this.device.addConnection(localConn);
        this.device.addApplicationEntity(localAe);
    }

    @PostConstruct
    void init() {
        this.deviceExecutor = Executors.newVirtualThreadPerTaskExecutor();
        this.scheduledExecutor = Executors.newSingleThreadScheduledExecutor();
        device.setExecutor(deviceExecutor);
        device.setScheduledExecutor(scheduledExecutor);

        int poolSize = props.getMaxAssociations();
        this.associationPool = new ArrayBlockingQueue<>(poolSize);
        this.associationPermits = new Semaphore(poolSize, true);

        log.info("DIMSE PACS adapter initialized: localAE={}, remoteAE={}@{}:{}, method=C_GET, pool={}",
                props.getLocalAeTitle(), props.getRemoteAeTitle(),
                props.getRemoteHost(), props.getRemotePort(),
                poolSize);
    }

    @PreDestroy
    void shutdown() {
        log.info("Shutting down DIMSE association pool");
        while (!associationPool.isEmpty()) {
            Association assoc = associationPool.poll();
            if (assoc != null && assoc.isReadyForDataTransfer()) {
                try {
                    assoc.release();
                } catch (IOException e) {
                    log.debug("Error releasing association on shutdown", e);
                }
            }
        }
        if (scheduledExecutor != null) {
            scheduledExecutor.shutdownNow();
        }
        if (deviceExecutor != null) {
            deviceExecutor.shutdownNow();
        }
    }

    @Override
    public Mono<List<DicomInstanceRef>> listStudyInstances(String studyInstanceUid) {
        return Mono.fromCallable(() -> performCFind(studyInstanceUid))
                .subscribeOn(Schedulers.boundedElastic())
                .transformDeferred(circuitBreaker.applyDicomWebCircuitBreakerMono())
                .doOnNext(list -> log.info("C-FIND returned {} instances for study {}",
                        list.size(), sanitizeForLog(studyInstanceUid)));
    }

    @Override
    public Flux<byte[]> retrieveInstance(String studyUid, String seriesUid, String instanceUid) {
        return Flux.<byte[]>create(sink -> {
            try {
                performCGetStreaming(studyUid, seriesUid, instanceUid, sink);
            } catch (Exception e) {
                sink.error(e);
            }
        }).subscribeOn(Schedulers.boundedElastic())
          .transformDeferred(circuitBreaker.applyDicomWebCircuitBreaker());
    }

    private List<DicomInstanceRef> performCFind(String studyUid) {
        log.debug("C-FIND: listing instances for study {}", sanitizeForLog(studyUid));

        List<String> seriesUids = findSeries(studyUid);
        log.debug("C-FIND: found {} series for study {}", seriesUids.size(), sanitizeForLog(studyUid));

        List<DicomInstanceRef> allInstances = new ArrayList<>();
        for (String seriesUid : seriesUids) {
            allInstances.addAll(findInstances(studyUid, seriesUid));
        }

        if (allInstances.isEmpty()) {
            throw new PacsException(ErrorType.STUDY_NOT_FOUND,
                    "No instances found via C-FIND for study: " + studyUid);
        }
        return allInstances;
    }

    private List<String> findSeries(String studyUid) {
        Attributes keys = new Attributes();
        keys.setString(Tag.QueryRetrieveLevel, VR.CS, "SERIES");
        keys.setString(Tag.StudyInstanceUID, VR.UI, studyUid);
        keys.setNull(Tag.SeriesInstanceUID, VR.UI);

        List<String> seriesUids = new ArrayList<>();
        Association assoc = null;
        try {
            assoc = borrowAssociation(buildCFindRQ());
            DimseRSPHandler handler = new DimseRSPHandler(assoc.nextMessageID()) {
                @Override
                public void onDimseRSP(Association as, Attributes cmd, Attributes data) {
                    super.onDimseRSP(as, cmd, data);
                    if (data != null) {
                        String uid = data.getString(Tag.SeriesInstanceUID);
                        if (uid != null) seriesUids.add(uid);
                    }
                }
            };
            assoc.cfind(UID.StudyRootQueryRetrieveInformationModelFind, 0, keys, null, handler);
            assoc.waitForOutstandingRSP();
            returnAssociation(assoc);
            assoc = null;
            return seriesUids;
        } catch (Exception e) {
            log.error("C-FIND Series level failed: {}", e.getMessage());
            throw new PacsException(ErrorType.PROTOCOL_ERROR, "C-FIND Series failed: " + e.getMessage(), e);
        } finally {
            closeQuietly(assoc);
        }
    }

    private List<DicomInstanceRef> findInstances(String studyUid, String seriesUid) {
        Attributes keys = new Attributes();
        keys.setString(Tag.QueryRetrieveLevel, VR.CS, "IMAGE");
        keys.setString(Tag.StudyInstanceUID, VR.UI, studyUid);
        keys.setString(Tag.SeriesInstanceUID, VR.UI, seriesUid);
        keys.setNull(Tag.SOPInstanceUID, VR.UI);

        List<DicomInstanceRef> results = new ArrayList<>();
        Association assoc = null;
        try {
            assoc = borrowAssociation(buildCFindRQ());
            DimseRSPHandler handler = new DimseRSPHandler(assoc.nextMessageID()) {
                @Override
                public void onDimseRSP(Association as, Attributes cmd, Attributes data) {
                    super.onDimseRSP(as, cmd, data);
                    if (data != null) {
                        String sUid = data.getString(Tag.StudyInstanceUID);
                        String seUid = data.getString(Tag.SeriesInstanceUID);
                        String iUid = data.getString(Tag.SOPInstanceUID);
                        if (sUid != null && seUid != null && iUid != null) {
                            results.add(new DicomInstanceRef(sUid, seUid, iUid));
                        }
                    }
                }
            };
            assoc.cfind(UID.StudyRootQueryRetrieveInformationModelFind, 0, keys, null, handler);
            assoc.waitForOutstandingRSP();
            returnAssociation(assoc);
            assoc = null;
            return results;
        } catch (Exception e) {
            log.error("C-FIND Image level failed for series {}: {}", seriesUid, e.getMessage());
            throw new PacsException(ErrorType.PROTOCOL_ERROR, "C-FIND Image failed: " + e.getMessage(), e);
        } finally {
            closeQuietly(assoc);
        }
    }

    private void performCGetStreaming(String studyUid, String seriesUid, String instanceUid, FluxSink<byte[]> sink) {
        log.debug("C-GET: retrieving instance {}", sanitizeForLog(instanceUid));

        Attributes keys = new Attributes();
        keys.setString(Tag.QueryRetrieveLevel, VR.CS, "IMAGE");
        keys.setString(Tag.StudyInstanceUID, VR.UI, studyUid);
        keys.setString(Tag.SeriesInstanceUID, VR.UI, seriesUid);
        keys.setString(Tag.SOPInstanceUID, VR.UI, instanceUid);

        CountDownLatch latch = new CountDownLatch(1);
        AtomicBoolean dataReceived = new AtomicBoolean(false);
        AtomicReference<Throwable> error = new AtomicReference<>();

        Association assoc = null;
        try {
            assoc = borrowAssociation(buildCGetRQ());

            DimseRSPHandler handler = new DimseRSPHandler(assoc.nextMessageID()) {
                @Override
                public void onDimseRSP(Association as, Attributes cmd, Attributes data) {
                    super.onDimseRSP(as, cmd, data);
                    int status = cmd.getInt(Tag.Status, -1);
                    if (status == Status.Success || status == Status.Pending
                            || status == Status.PendingWarning) {
                        if (data != null) {
                            dataReceived.set(true);
                            try {
                                String sopClassUid = data.getString(Tag.SOPClassUID);
                                String tsUid = UID.ExplicitVRLittleEndian;

                                if (sopClassUid != null) {
                                    for (PresentationContext pc : as.getAAssociateAC().getPresentationContexts()) {
                                        if (pc.isAccepted() && sopClassUid.equals(pc.getAbstractSyntax())) {
                                            tsUid = pc.getTransferSyntax();
                                            break;
                                        }
                                    }
                                }

                                try (DicomOutputStream dos = new DicomOutputStream(new FluxOutputStream(sink), tsUid)) {
                                    String sopInstanceUid = data.getString(Tag.SOPInstanceUID);
                                    Attributes fmi = Attributes.createFileMetaInformation(
                                            sopInstanceUid != null ? sopInstanceUid : instanceUid,
                                            sopClassUid != null ? sopClassUid : UID.SecondaryCaptureImageStorage,
                                            tsUid);
                                    dos.writeFileMetaInformation(fmi);
                                    data.writeTo(dos);
                                }
                            } catch (IOException e) {
                                log.error("Error serializing C-GET response for {}", instanceUid, e);
                                error.set(e);
                            }
                        }
                    } else if (status != Status.Pending && status != Status.PendingWarning && status != Status.Success) {
                         error.set(new PacsException(ErrorType.PROTOCOL_ERROR, "C-GET failed with status: " + Integer.toHexString(status)));
                    }

                    if (status != Status.Pending && status != Status.PendingWarning) {
                        latch.countDown();
                    }
                }
            };

            assoc.cget(UID.StudyRootQueryRetrieveInformationModelGet,
                    0, keys, null, handler);

            if (!latch.await(props.getResponseTimeoutSeconds(), TimeUnit.SECONDS)) {
                sink.error(new PacsException(ErrorType.TIMEOUT,
                        "C-GET timeout for instance: " + instanceUid));
                return;
            }

            returnAssociation(assoc);
            assoc = null;

            if (error.get() != null) {
                sink.error(error.get() instanceof PacsException ? error.get() : 
                    new PacsException(ErrorType.PROTOCOL_ERROR, "C-GET error: " + error.get().getMessage(), error.get()));
            } else if (!dataReceived.get()) {
                sink.error(new PacsException(ErrorType.STUDY_NOT_FOUND,
                        "C-GET returned no data for instance: " + instanceUid));
            } else {
                sink.complete();
            }

        } catch (Exception e) {
            sink.error(e instanceof PacsException ? e :
                    new PacsException(ErrorType.UNAVAILABLE, "C-GET error for " + instanceUid + ": " + e.getMessage(), e));
        } finally {
            closeQuietly(assoc);
        }
    }

    private static class FluxOutputStream extends OutputStream {
        private static final int BUFFER_SIZE = 8192;
        private final FluxSink<byte[]> sink;
        private byte[] buf = new byte[BUFFER_SIZE];
        private int pos = 0;

        public FluxOutputStream(FluxSink<byte[]> sink) {
            this.sink = sink;
        }

        @Override
        public void write(int b) {
            buf[pos++] = (byte) b;
            if (pos >= BUFFER_SIZE) {
                flushBuffer();
            }
        }

        @Override
        public void write(byte[] b, int off, int len) {
            if (len > 0) {
                if (pos > 0) {
                    flushBuffer();
                }
                sink.next(Arrays.copyOfRange(b, off, off + len));
            }
        }

        @Override
        public void flush() {
            if (pos > 0) {
                flushBuffer();
            }
        }

        @Override
        public void close() {
            flush();
        }

        private void flushBuffer() {
            if (pos > 0) {
                sink.next(Arrays.copyOfRange(buf, 0, pos));
                pos = 0;
            }
        }
    }

    private Association borrowAssociation(AAssociateRQ rq) throws IOException, InterruptedException, GeneralSecurityException, IncompatibleConnectionException {
        if (!associationPermits.tryAcquire(props.getResponseTimeoutSeconds(), TimeUnit.SECONDS)) {
            throw new PacsException(ErrorType.TIMEOUT,
                    "Timed out waiting for an available DIMSE association");
        }

        Association assoc = associationPool.poll();
        if (assoc != null && assoc.isReadyForDataTransfer()) {
            log.debug("Reusing pooled DIMSE association");
            return assoc;
        }

        log.debug("Opening new DIMSE association to {}@{}:{}",
                props.getRemoteAeTitle(), props.getRemoteHost(), props.getRemotePort());

        Connection remoteConn = new Connection();
        remoteConn.setHostname(props.getRemoteHost());
        remoteConn.setPort(props.getRemotePort());
        remoteConn.setConnectTimeout(Math.toIntExact((long) props.getConnectionTimeoutSeconds() * 1000));
        remoteConn.setRequestTimeout(Math.toIntExact((long) props.getResponseTimeoutSeconds() * 1000));

        try {
            return localAe.connect(remoteConn, rq);
        } catch (IOException | InterruptedException | GeneralSecurityException | IncompatibleConnectionException e) {
            associationPermits.release();
            throw e;
        }
    }

    private void returnAssociation(Association assoc) {
        if (assoc == null) {
            return;
        }

        try {
            if (assoc.isReadyForDataTransfer()) {
                if (!associationPool.offer(assoc)) {
                    try {
                        assoc.release();
                    } catch (IOException e) {
                        log.debug("Error releasing excess association", e);
                    }
                }
            } else {
                abortQuietly(assoc);
            }
        } finally {
            associationPermits.release();
        }
    }

    private void closeQuietly(Association assoc) {
        if (assoc != null) {
            abortQuietly(assoc);
            associationPermits.release();
        }
    }

    private void abortQuietly(Association assoc) {
        try {
            if (assoc.isReadyForDataTransfer()) {
                assoc.abort();
            }
        } catch (Exception e) {
            log.debug("Error aborting association", e);
        }
    }

    private AAssociateRQ buildCFindRQ() {
        AAssociateRQ rq = new AAssociateRQ();
        rq.setCalledAET(props.getRemoteAeTitle());
        rq.setCallingAET(props.getLocalAeTitle());
        rq.addPresentationContext(new PresentationContext(
                1, UID.StudyRootQueryRetrieveInformationModelFind, FIND_TRANSFER_SYNTAXES));
        return rq;
    }

    private AAssociateRQ buildCGetRQ() {
        AAssociateRQ rq = new AAssociateRQ();
        rq.setCalledAET(props.getRemoteAeTitle());
        rq.setCallingAET(props.getLocalAeTitle());

        int pcId = 1;
        rq.addPresentationContext(new PresentationContext(
                pcId, UID.StudyRootQueryRetrieveInformationModelGet, FIND_TRANSFER_SYNTAXES));
        pcId += 2;

        String[] storageSopClasses = {
                // Primary imaging modalities
                UID.CTImageStorage, UID.MRImageStorage,
                UID.ComputedRadiographyImageStorage,
                UID.DigitalXRayImageStorageForPresentation,
                UID.DigitalXRayImageStorageForProcessing,
                UID.DigitalMammographyXRayImageStorageForPresentation,
                UID.DigitalMammographyXRayImageStorageForProcessing,
                UID.UltrasoundImageStorage, UID.UltrasoundMultiFrameImageStorage,
                UID.NuclearMedicineImageStorage, UID.SecondaryCaptureImageStorage,
                UID.PositronEmissionTomographyImageStorage,
                UID.XRayAngiographicImageStorage, UID.XRayRadiofluoroscopicImageStorage,
                // Enhanced/multi-frame modalities
                UID.EnhancedCTImageStorage, UID.EnhancedMRImageStorage,
                UID.EnhancedMRColorImageStorage,
                UID.EnhancedXAImageStorage, UID.EnhancedXRFImageStorage,
                UID.EnhancedUSVolumeStorage,
                UID.BreastTomosynthesisImageStorage,
                UID.BreastProjectionXRayImageStorageForPresentation,
                UID.BreastProjectionXRayImageStorageForProcessing,
                UID.MultiFrameSingleBitSecondaryCaptureImageStorage,
                UID.MultiFrameGrayscaleByteSecondaryCaptureImageStorage,
                UID.MultiFrameGrayscaleWordSecondaryCaptureImageStorage,
                UID.MultiFrameTrueColorSecondaryCaptureImageStorage,
                // Structured Reports & Key Objects
                UID.BasicTextSRStorage, UID.EnhancedSRStorage,
                UID.ComprehensiveSRStorage, UID.Comprehensive3DSRStorage,
                UID.KeyObjectSelectionDocumentStorage,
                UID.MammographyCADSRStorage, UID.ChestCADSRStorage,
                // Presentation States
                UID.GrayscaleSoftcopyPresentationStateStorage,
                UID.ColorSoftcopyPresentationStateStorage,
                UID.PseudoColorSoftcopyPresentationStateStorage,
                UID.BlendingSoftcopyPresentationStateStorage,
                // Encapsulated documents
                UID.EncapsulatedPDFStorage, UID.EncapsulatedCDAStorage,
                UID.EncapsulatedSTLStorage,
                // Radiation Therapy
                UID.RTPlanStorage, UID.RTDoseStorage,
                UID.RTStructureSetStorage, UID.RTBeamsTreatmentRecordStorage,
                UID.RTIonPlanStorage, UID.RTIonBeamsTreatmentRecordStorage,
                // Waveforms
                UID.TwelveLeadECGWaveformStorage, UID.GeneralECGWaveformStorage,
                UID.AmbulatoryECGWaveformStorage,
                // Segmentation & parametric maps
                UID.SegmentationStorage, UID.ParametricMapStorage,
                // VL (Visible Light) and Pathology
                UID.VLPhotographicImageStorage, UID.VLEndoscopicImageStorage,
                UID.VLMicroscopicImageStorage,
                UID.VLSlideCoordinatesMicroscopicImageStorage,
                UID.VLWholeSlideMicroscopyImageStorage,
                // Ophthalmology
                UID.OphthalmicTomographyImageStorage,
                UID.OphthalmicPhotography8BitImageStorage,
                UID.OphthalmicPhotography16BitImageStorage,
                // Raw data & spectroscopy
                UID.RawDataStorage, UID.MRSpectroscopyStorage,
                // Video
                UID.VideoEndoscopicImageStorage, UID.VideoPhotographicImageStorage
        };

        for (String sopClass : storageSopClasses) {
            rq.addPresentationContext(new PresentationContext(
                    pcId, sopClass, STORAGE_TRANSFER_SYNTAXES));
            pcId += 2;
        }

        return rq;
    }

}
