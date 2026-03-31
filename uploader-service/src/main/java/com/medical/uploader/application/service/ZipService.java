package com.medical.uploader.application.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

@Service
public class ZipService {
    private static final Logger log = LoggerFactory.getLogger(ZipService.class);

    public List<Path> unzip(Path zipFile, Path targetDir) throws IOException {
        List<Path> unzippedFiles = new ArrayList<>();
        Files.createDirectories(targetDir);
        
        try (ZipInputStream zis = new ZipInputStream(new FileInputStream(zipFile.toFile()))) {
            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) {
                    zis.closeEntry();
                    continue;
                }
                
                String fileName = entry.getName();
                Path targetFile = targetDir.resolve(fileName).normalize();
                
                // Security check: zip slip
                if (!targetFile.startsWith(targetDir)) {
                    log.warn("Skipping zip entry {} due to path traversal attempt", fileName);
                    zis.closeEntry();
                    continue;
                }
                
                Files.createDirectories(targetFile.getParent());
                Files.copy(zis, targetFile, StandardCopyOption.REPLACE_EXISTING);
                unzippedFiles.add(targetFile);
                zis.closeEntry();
            }
        }
        log.debug("Extracted {} files from ZIP: {}", unzippedFiles.size(), zipFile.getFileName());
        return unzippedFiles;
    }
}
