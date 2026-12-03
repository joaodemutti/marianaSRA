package com.senai.mariana;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class MarianaApplication {

	public static void main(String[] args) {
		SpringApplication.run(MarianaApplication.class, args);
	}

}
