package com.medical.uploader;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@ComponentScan({"com.medical.uploader", "com.medical.common"})
public class UploaderApplication {

    public static void main(String[] args) {
        SpringApplication.run(UploaderApplication.class, args);
    }
}
