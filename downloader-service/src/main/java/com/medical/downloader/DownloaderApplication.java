package com.medical.downloader;

import com.medical.downloader.infrastructure.pacs.PacsProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.ComponentScan;

@SpringBootApplication
@ComponentScan({"com.medical.downloader", "com.medical.common"})
@EnableConfigurationProperties(PacsProperties.class)
public class DownloaderApplication {

    public static void main(String[] args) {
        SpringApplication.run(DownloaderApplication.class, args);
    }
}
