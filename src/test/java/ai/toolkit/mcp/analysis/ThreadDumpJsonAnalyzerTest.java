package ai.toolkit.mcp.analysis;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ThreadDumpJsonAnalyzerTest {

    private final ObjectMapper mapper = new ObjectMapper();
    private final ThreadDumpJsonAnalyzer analyzer = new ThreadDumpJsonAnalyzer();

    private JsonNode dump(String json) throws Exception {
        return mapper.readTree(json);
    }

    @Test
    void detectsAbBaDeadlockCycle() throws Exception {
        // worker-A holds monitor 1 waits for monitor 2; worker-B holds 2 waits for 1
        String json = """
                {"threads":[
                  {"threadName":"worker-A","threadId":54,"threadState":"BLOCKED",
                   "lockOwnerId":55,"lockOwnerName":"worker-B",
                   "lockInfo":{"className":"java.lang.Object","identityHashCode":1},
                   "stackTrace":[{"className":"com.example.ShopService","methodName":"charge","fileName":"ShopService.java","lineNumber":42},
                                 {"className":"java.lang.Thread","methodName":"run","fileName":"Thread.java","lineNumber":1}]},
                  {"threadName":"worker-B","threadId":55,"threadState":"BLOCKED",
                   "lockOwnerId":54,"lockOwnerName":"worker-A",
                   "lockInfo":{"className":"java.lang.Object","identityHashCode":2},
                   "stackTrace":[{"className":"com.example.PaymentService","methodName":"refund","fileName":"PaymentService.java","lineNumber":17},
                                 {"className":"java.lang.Thread","methodName":"run","fileName":"Thread.java","lineNumber":1}]},
                  {"threadName":"http-worker","threadId":60,"threadState":"RUNNABLE","lockOwnerId":-1,
                   "stackTrace":[{"className":"com.example.OrderController","methodName":"checkout","fileName":"OrderController.java","lineNumber":9}]}
                ]}
                """;
        ThreadDumpJsonAnalyzer.Report r = analyzer.analyze(dump(json),
                new ThreadDumpJsonAnalyzer.Options().appPackage("com.example"));

        assertThat(r.deadlocks).hasSize(1);
        assertThat(r.deadlocks.get(0).threadNames).hasSize(2);
        assertThat(r.deadlocks.get(0).description).contains("worker-A").contains("worker-B");
        assertThat(r.totalThreads).isEqualTo(3);
        assertThat(r.stateCounts.get("BLOCKED")).isEqualTo(2);
    }

    @Test
    void noDeadlockWhenLockChainIsLinear() throws Exception {
        // A waits on B, B is RUNNABLE (holds no conflicting lock) → no cycle
        String json = """
                {"threads":[
                  {"threadName":"a","threadId":1,"threadState":"BLOCKED","lockOwnerId":2,"lockOwnerName":"b",
                   "lockInfo":{"className":"java.lang.Object","identityHashCode":1},"stackTrace":[]},
                  {"threadName":"b","threadId":2,"threadState":"RUNNABLE","lockOwnerId":-1,"stackTrace":[]}
                ]}
                """;
        ThreadDumpJsonAnalyzer.Report r = analyzer.analyze(dump(json), null);
        assertThat(r.deadlocks).isEmpty();
        assertThat(r.blockedThreads).hasSize(1);
        assertThat(r.blockedThreads.get(0).blockedOnOwner).isEqualTo("b");
    }

    @Test
    void groupsIdenticalStacksAndCounts() throws Exception {
        StringBuilder threads = new StringBuilder("{\"threads\":[");
        for (int i = 0; i < 5; i++) {
            if (i > 0) threads.append(',');
            threads.append("""
                    {"threadName":"pool-%d","threadId":%d,"threadState":"WAITING","lockOwnerId":-1,
                     "stackTrace":[{"className":"com.example.Worker","methodName":"process","fileName":"W.java","lineNumber":10},
                                   {"className":"java.util.concurrent.ThreadPoolExecutor","methodName":"runWorker","fileName":"TPE.java","lineNumber":1}]}
                    """.formatted(i, 100 + i));
        }
        threads.append("]}");
        ThreadDumpJsonAnalyzer.Report r = analyzer.analyze(dump(threads.toString()),
                new ThreadDumpJsonAnalyzer.Options().appPackage("com.example"));
        assertThat(r.stackGroups.get(0).count).isEqualTo(5);
        assertThat(r.stackGroups.get(0).signature).contains("com.example.Worker.process");
    }

    @Test
    void autoDetectsAppPackage() throws Exception {
        String json = """
                {"threads":[
                  {"threadName":"t1","threadId":1,"threadState":"RUNNABLE","lockOwnerId":-1,
                   "stackTrace":[{"className":"com.acme.billing.InvoiceService","methodName":"charge","fileName":"I.java","lineNumber":1},
                                 {"className":"org.springframework.web.servlet.DispatcherServlet","methodName":"doDispatch","fileName":"D.java","lineNumber":1}]},
                  {"threadName":"t2","threadId":2,"threadState":"RUNNABLE","lockOwnerId":-1,
                   "stackTrace":[{"className":"com.acme.billing.OrderService","methodName":"place","fileName":"O.java","lineNumber":1},
                                 {"className":"org.springframework.web.servlet.DispatcherServlet","methodName":"doDispatch","fileName":"D.java","lineNumber":1}]}
                ]}
                """;
        ThreadDumpJsonAnalyzer.Report r = analyzer.analyze(dump(json), null);
        assertThat(r.detectedAppPackage).isEqualTo("com.acme");
    }

    @Test
    void handlesEmptyAndMalformedPayloads() throws Exception {
        ThreadDumpJsonAnalyzer.Report r = analyzer.analyze(dump("{\"threads\":[]}"), null);
        assertThat(r.totalThreads).isZero();
        assertThat(r.deadlocks).isEmpty();

        r = analyzer.analyze(dump("{}"), null);
        assertThat(r.notes).contains("No 'threads' array");

        r = analyzer.analyze(null, null);
        assertThat(r.notes).contains("No 'threads' array");
    }

    @Test
    void blockedThreadsSurfaceAppFrames() throws Exception {
        String json = """
                {"threads":[
                  {"threadName":"stuck","threadId":9,"threadState":"BLOCKED","lockOwnerId":8,"lockOwnerName":"holder",
                   "blockedTime":5000,"lockInfo":{"className":"com.example.InventoryLock","identityHashCode":9},
                   "stackTrace":[{"className":"com.example.Warehouse","methodName":"reserve","fileName":"W.java","lineNumber":33},
                                 {"className":"java.lang.Thread","methodName":"run","fileName":"T.java","lineNumber":1}]}
                ]}
                """;
        ThreadDumpJsonAnalyzer.Report r = analyzer.analyze(dump(json),
                new ThreadDumpJsonAnalyzer.Options().appPackage("com.example"));
        assertThat(r.blockedThreads).hasSize(1);
        assertThat(r.blockedThreads.get(0).appFrames).contains("com.example.Warehouse.reserve");
        assertThat(r.blockedThreads.get(0).blockedOnLock).isEqualTo("com.example.InventoryLock");
    }
}
