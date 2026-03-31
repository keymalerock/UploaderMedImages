package com.medical.downloader.domain.port;

import reactor.core.publisher.Flux;

public interface PacsTransferPort {

    Flux<byte[]> fetchFile(String objectKey);
}
