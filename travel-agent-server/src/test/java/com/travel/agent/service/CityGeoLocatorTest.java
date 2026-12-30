package com.travel.agent.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.travel.agent.config.AmapProperties;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServiceUnavailable;

class CityGeoLocatorTest {
    @Test
    void fallbackFailureDoesNotLogSearchTextOrResponse() {
        var locator = new CityGeoLocator(new AmapProperties(), new SimpleMeterRegistry());
        var builder = RestClient.builder();
        var server = MockRestServiceServer.bindTo(builder).build();
        server.expect(request -> assertThat(request.getURI().getHost()).isEqualTo("nominatim.openstreetmap.org"))
                .andRespond(withServiceUnavailable().body("PRIVATE_RESPONSE"));
        ReflectionTestUtils.setField(locator, "nominatimClient", builder.build());

        Logger logger = (Logger) LoggerFactory.getLogger(CityGeoLocator.class);
        Level previous = logger.getLevel();
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        logger.setLevel(Level.INFO);
        try {
            assertThat(locator.locateCity("PRIVATE_PLACE\r\nSECOND_LINE")).isNull();
        } finally {
            logger.setLevel(previous);
            logger.detachAppender(events);
            events.stop();
        }

        server.verify();
        assertThat(events.list).singleElement().satisfies(event -> {
            assertThat(event.getFormattedMessage()).contains("Nominatim 定位不可达", "ServiceUnavailable")
                    .doesNotContain("PRIVATE_PLACE", "SECOND_LINE", "PRIVATE_RESPONSE");
            assertThat(event.getThrowableProxy()).isNull();
        });
    }
}
