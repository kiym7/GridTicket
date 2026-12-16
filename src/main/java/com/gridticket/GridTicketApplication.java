package com.gridticket;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
@MapperScan("com.gridticket.mapper")
public class GridTicketApplication {
    public static void main(String[] args) {
        SpringApplication.run(GridTicketApplication.class, args);
    }
}
