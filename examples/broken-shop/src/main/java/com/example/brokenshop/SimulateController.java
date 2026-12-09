package com.example.brokenshop;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Intentionally-broken endpoints for MCP diagnostic demos.
 *
 * <ul>
 *   <li>{@code /simulate/deadlock} — two threads deadlock on shared monitors
 *       (AB-BA lock ordering), permanently BLOCKED in /actuator/threaddump.</li>
 *   <li>{@code /simulate/db-leak} — acquires a HikariCP connection and never
 *       returns it; after maximum-pool-size calls the pool is exhausted.</li>
 *   <li>{@code /simulate/slow-checkout} — sleeps 2-7s and randomly returns 500,
 *       producing latency and error-rate signal.</li>
 * </ul>
 */
@RestController
@RequestMapping("/simulate")
public class SimulateController {

    private final DataSource dataSource;
    private final Random random = new Random();

    /** Leaked connections — held forever to exhaust the pool. */
    private static final CopyOnWriteArrayList<Connection> LEAKED = new CopyOnWriteArrayList<>();

    /** Shared monitors for the deadlock demo. */
    private static final Object LOCK_A = new Object();
    private static final Object LOCK_B = new Object();

    public SimulateController(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    /**
     * Spawns a pair of threads that lock LOCK_A→LOCK_B and LOCK_B→LOCK_A.
     * Once both are inside their outer synchronized block they deadlock
     * permanently; the loop re-arms the deadlock if the first attempt misses.
     */
    @GetMapping("/deadlock")
    public ResponseEntity<Map<String, Object>> deadlock() {
        Thread t1 = new Thread(() -> {
            while (true) {
                synchronized (LOCK_A) {
                    synchronized (LOCK_B) {
                        try { Thread.sleep(10); } catch (InterruptedException ignored) {}
                    }
                }
            }
        }, "deadlock-worker-A");
        Thread t2 = new Thread(() -> {
            while (true) {
                synchronized (LOCK_B) {
                    synchronized (LOCK_A) {
                        try { Thread.sleep(10); } catch (InterruptedException ignored) {}
                    }
                }
            }
        }, "deadlock-worker-B");
        t1.setDaemon(true);
        t2.setDaemon(true);
        t1.start();
        t2.start();
        return ResponseEntity.ok(Map.of(
                "status", "deadlock threads spawned",
                "hint", "wait ~2s then check /actuator/threaddump for deadlock-worker-A/B BLOCKED"));
    }

    /**
     * Leaks one HikariCP connection per call. With maximum-pool-size=2 the
     * pool is exhausted after two calls; subsequent DB work blocks forever.
     */
    @GetMapping("/db-leak")
    public ResponseEntity<Map<String, Object>> dbLeak() throws Exception {
        Connection conn = dataSource.getConnection();
        LEAKED.add(conn); // never closed — the leak
        return ResponseEntity.ok(Map.of(
                "status", "connection leaked",
                "leakedTotal", LEAKED.size(),
                "hint", "pool maximum-pool-size is 2 — two more leaks exhaust it"));
    }

    /** High latency + intermittent 500s for HTTP metric signal. */
    @GetMapping("/slow-checkout")
    public ResponseEntity<Map<String, Object>> slowCheckout() throws Exception {
        int sleepMs = 2000 + random.nextInt(5000);
        Thread.sleep(sleepMs);
        if (random.nextInt(10) < 3) {
            return ResponseEntity.status(500).body(Map.of(
                    "error", "Payment gateway timeout",
                    "checkoutId", "ck-" + random.nextInt(10000)));
        }
        return ResponseEntity.ok(Map.of(
                "status", "checkout complete",
                "totalMs", sleepMs));
    }
}
