package dev.seatlock;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import static org.springframework.http.HttpStatus.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class BookingService {
    public record Booking(UUID id, String seat, String state, long expiresAt) {}
    public record Event(UUID id, String seat, String type, long createdAt) {}
    private final JdbcClient sql;
    private final Clock clock;
    private final long ttl;

    public BookingService(JdbcClient sql, Clock clock, @Value("${booking.ttl}") Duration ttl) {
        this.sql = sql;
        this.clock = clock;
        this.ttl = ttl.toMillis();
        if (this.ttl <= 0) throw new IllegalArgumentException("Invalid booking.ttl");
    }

    // All writers lock the same permanent seat row, even before the first booking exists.
    private long lockSeat(String seat) {
        sql.sql("select id from seats where id=? for update").param(seat)
            .query(String.class).optional().orElseThrow(() -> new ResponseStatusException(NOT_FOUND,"Unknown seat"));
        long now = clock.millis();
        sql.sql("update bookings set state='EXPIRED' where seat=? and state='HELD' and expires_at<=?")
            .params(seat,now).update();
        return now;
    }

    public Booking hold(String seat, String key) {
        if (!key.matches("[a-zA-Z0-9_-]{1,80}")) throw new ResponseStatusException(BAD_REQUEST,"Invalid key");
        long now = lockSeat(seat);
        var previous = sql.sql("select id,seat,state,expires_at from bookings where seat=? and request_key=?")
            .params(seat,key).query(Booking.class).optional();
        if (previous.isPresent()) return previous.get();
        if (sql.sql("select count(*) from bookings where seat=? and state in ('HELD','CONFIRMED')")
                .param(seat).query(Integer.class).single() > 0) {
            throw new ResponseStatusException(CONFLICT,"Seat unavailable");
        }
        Booking b = new Booking(UUID.randomUUID(),seat,"HELD",now+ttl);
        sql.sql("insert into bookings(id,seat,request_key,state,expires_at) values(?,?,?,?,?)")
            .params(b.id(),seat,key,b.state(),b.expiresAt()).update();
        return b;
    }

    private Booking find(UUID id) {
        return sql.sql("select id,seat,state,expires_at from bookings where id=?").param(id)
            .query(Booking.class).optional().orElseThrow(() -> new ResponseStatusException(NOT_FOUND,"Unknown booking"));
    }

    public Booking change(UUID id, boolean confirm) {
        long now = lockSeat(find(id).seat());
        Booking b = find(id); // Re-read after acquiring the lock.
        String target = confirm ? "CONFIRMED" : "CANCELLED";
        if (target.equals(b.state())) return b;
        if (!"HELD".equals(b.state())) throw new ResponseStatusException(CONFLICT,b.state());
        sql.sql("update bookings set state=? where id=?").params(target,id).update();
        if (confirm) {
            sql.sql("insert into outbox(event_id,created_at) values(?,?)").params(id,now).update();
        }
        return find(id);
    }

    public List<Event> pending() {
        return sql.sql("""
            select o.event_id as id,b.seat,'booking.confirmed' as type,o.created_at
            from outbox o join bookings b on b.id=o.event_id
            where delivered_at is null order by created_at,event_id limit 50
            """).query(Event.class).list();
    }

    public void acknowledge(UUID id) {
        if (sql.sql("update outbox set delivered_at=coalesce(delivered_at,?) where event_id=?")
                .params(clock.millis(),id).update()==0) throw new ResponseStatusException(NOT_FOUND);
    }
}
