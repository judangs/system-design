package org.study.events

import org.apache.kafka.clients.admin.NewTopic
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.annotation.Profile
import org.springframework.kafka.config.TopicBuilder
import org.springframework.kafka.listener.DefaultErrorHandler
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.util.backoff.FixedBackOff

const val BOOKING_EVENTS_TOPIC = "booking-events"

@Configuration(proxyBeanMethods = false)
@Profile("events-relay", "events-notifier")
class BookingTopicConfiguration {
    @Bean
    fun bookingEventsTopic(): NewTopic = TopicBuilder.name(BOOKING_EVENTS_TOPIC).partitions(3).replicas(1).build()
}

@Configuration(proxyBeanMethods = false)
@Profile("events-relay")
@EnableScheduling
class OutboxSchedulingConfiguration

@Configuration(proxyBeanMethods = false)
@Profile("events-notifier")
class NotifierErrorConfiguration {
    @Bean
    fun notifierErrorHandler(): DefaultErrorHandler =
        DefaultErrorHandler(FixedBackOff(1_000, FixedBackOff.UNLIMITED_ATTEMPTS)).apply {
            setClassifications(emptyMap(), true)
            setAckAfterHandle(false)
        }
}
