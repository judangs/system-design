package org.study

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.context.annotation.Bean
import java.time.Clock

@SpringBootApplication
class TicketApplication {
    @Bean
    fun bookingClock(): Clock = Clock.systemUTC()
}

fun main(args: Array<String>) {
    runApplication<TicketApplication>(*args)
}
