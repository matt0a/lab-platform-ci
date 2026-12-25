package gy.gov.moh.nphrl.labplatform;

import org.springframework.boot.SpringApplication;

public class TestLabPlatformApplication {

    public static void main(String[] args) {
        SpringApplication.from(LabPlatformApplication::main)
                .with(TestcontainersConfiguration.class)
                .run(args);
    }
}
