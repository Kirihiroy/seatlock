package dev.seatlock;

import java.time.*;
import java.util.concurrent.*;
import java.util.stream.IntStream;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:test;MODE=PostgreSQL;LOCK_TIMEOUT=15000",
    "spring.datasource.username=sa","spring.datasource.password=","booking.ttl=PT5M"})
class BookingTest {
    @Autowired BookingService service;
    @Autowired JdbcClient sql;

    @BeforeEach void clear() {
        sql.sql("delete from outbox").update();
        sql.sql("delete from bookings").update();
    }

    @Test void onlyOneWinnerAmong32Requests() throws Exception {
        try (var pool = Executors.newFixedThreadPool(32)) {
            var barrier = new CyclicBarrier(32);
            var tasks = IntStream.range(0,32).mapToObj(i -> pool.submit(() -> {
                barrier.await(10,TimeUnit.SECONDS);
                try {
                    service.hold("A1","request-"+i);
                    return 1;
                } catch (ResponseStatusException e) {
                    assertEquals(409,e.getStatusCode().value());
                    return 0;
                }
            })).toList();
            int wins = 0;
            for (var f:tasks) wins+=f.get(25,TimeUnit.SECONDS);
            assertEquals(1,wins);
            assertEquals(1,sql.sql("select count(*) from bookings").query(Integer.class).single());
        }
    }

    @Test void sameKeySameBooking() {
        var b=service.hold("A1","k");
        assertEquals(b,service.hold("A1","k"));
        assertNotEquals(b.id(),service.hold("B1","k").id());
    }

    @Test void expiredHoldCanNeverBeConfirmed() {
        var b=service.hold("A1","k");
        sql.sql("update bookings set expires_at=0 where id=?").param(b.id()).update();
        assertEquals(409,assertThrows(ResponseStatusException.class,()->service.change(b.id(),true)).getStatusCode().value());
        assertEquals("HELD",service.hold("A1","new").state());
        assertEquals("EXPIRED",service.hold("A1","k").state());
        assertTrue(service.pending().isEmpty());
    }

    @Test void cancelReleasesSeat() {
        var b=service.hold("A1","k");
        assertEquals("CANCELLED",service.change(b.id(),false).state());
        assertEquals("HELD",service.hold("A1","other").state());
        assertThrows(ResponseStatusException.class,()->service.change(b.id(),true));
    }

    @Test void confirmEmitsOneEventAndAckIsIdempotent() {
        var b=service.hold("A1","k");
        assertEquals("CONFIRMED",service.change(b.id(),true).state());
        service.change(b.id(),true);
        assertThrows(ResponseStatusException.class,()->service.change(b.id(),false));
        assertEquals(1,service.pending().size());
        assertEquals(b.id(),service.pending().getFirst().id());
        service.acknowledge(b.id());
        service.acknowledge(b.id());
        assertTrue(service.pending().isEmpty());
    }

    @Test void failureToWriteEventRollsBackConfirmation() {
        var b=service.hold("B1","k");
        sql.sql("insert into outbox(event_id,created_at) values(?,0)").param(b.id()).update();
        assertThrows(org.springframework.dao.DuplicateKeyException.class,()->service.change(b.id(),true));
        assertEquals("HELD",service.hold("B1","k").state());
    }
}
