import com.sun.tools.attach.VirtualMachine;
import java.time.Instant;
import javax.management.MBeanServerConnection;
import javax.management.ObjectName;
import javax.management.remote.JMXConnector;
import javax.management.remote.JMXConnectorFactory;
import javax.management.remote.JMXServiceURL;

/**
 * S2.11 investigation helper (perf/investigate.sh with DIAG_JVM=1), not part of the application. Attaches to the
 * local backend JVM and prints, once a second, the Tomcat connector (connections, busy threads, requests, errors,
 * longest request) and the Hikari pool (active, idle, waiting) read from their MBeans. Needs the throwaway backend
 * started with --server.tomcat.mbeanregistry.enabled=true and --spring.datasource.hikari.register-mbeans=true.
 * Prints counts and times only.
 *
 * <p>Run: {@code java --add-modules jdk.attach perf/JmxSampler.java <pid> <seconds>}
 */
public final class JmxSampler {

    private JmxSampler() {}

    public static void main(String[] args) throws Exception {
        String pid = args[0];
        int seconds = Integer.parseInt(args[1]);
        VirtualMachine vm = VirtualMachine.attach(pid);
        String address = vm.startLocalManagementAgent();
        vm.detach();
        try (JMXConnector connector = JMXConnectorFactory.connect(new JMXServiceURL(address))) {
            MBeanServerConnection server = connector.getMBeanServerConnection();
            for (int second = 0; second < seconds; second++) {
                StringBuilder line = new StringBuilder("jmx ").append(Instant.now());
                append(line, server, "Tomcat:type=ThreadPool,*", "connectionCount", "maxConnections",
                        "currentThreadsBusy", "currentThreadCount");
                append(line, server, "Tomcat:type=GlobalRequestProcessor,*", "requestCount", "errorCount",
                        "maxTime", "processingTime");
                append(line, server, "com.zaxxer.hikari:type=Pool*", "ActiveConnections", "IdleConnections",
                        "ThreadsAwaitingConnection", "TotalConnections");
                System.out.println(line);
                Thread.sleep(1000);
            }
        }
    }

    private static void append(StringBuilder line, MBeanServerConnection server, String pattern, String... names)
            throws Exception {
        for (ObjectName bean : server.queryNames(new ObjectName(pattern), null)) {
            for (String name : names) {
                Object value;
                try {
                    value = server.getAttribute(bean, name);
                } catch (Exception unavailable) {
                    value = "?";
                }
                line.append(' ').append(name).append('=').append(value);
            }
        }
    }
}
