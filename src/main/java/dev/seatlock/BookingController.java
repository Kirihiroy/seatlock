package dev.seatlock;

import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import dev.seatlock.BookingService.*;

@RestController
public class BookingController {
    private final BookingService service;
    public BookingController(BookingService service) { this.service = service; }

    @PostMapping("/seats/{seat}/hold")
    Booking hold(@PathVariable String seat, @RequestHeader("Idempotency-Key") String key) {
        return service.hold(seat,key);
    }

    @PostMapping("/bookings/{id}/confirm")
    Booking confirm(@PathVariable UUID id) { return service.change(id,true); }

    @DeleteMapping("/bookings/{id}")
    Booking cancel(@PathVariable UUID id) { return service.change(id,false); }

    @GetMapping("/outbox")
    List<Event> pending() { return service.pending(); }

    @PostMapping("/outbox/{id}/ack")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void acknowledge(@PathVariable UUID id) { service.acknowledge(id); }
}
